package org.evomaster.client.java.controller;

import org.evomaster.client.java.controller.api.dto.ActionDto;
import org.evomaster.client.java.controller.api.dto.BootTimeInfoDto;
import org.evomaster.client.java.controller.api.dto.UnitsInfoDto;
import org.evomaster.client.java.controller.api.dto.problem.rpc.ScheduleTaskInvocationDto;
import org.evomaster.client.java.instrumentation.*;
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer;
import org.evomaster.client.java.instrumentation.staticstate.ObjectiveRecorder;
import org.evomaster.client.java.instrumentation.staticstate.UnitsInfoRecorder;
import org.evomaster.client.java.utils.SimpleLogger;
import org.evomaster.client.java.controller.internal.SutController;
import org.evomaster.client.java.instrumentation.external.JarAgentLocator;
import org.evomaster.client.java.instrumentation.external.ServerController;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public abstract class ExternalSutController extends SutController {

    /**
     * System property to avoid printing the console output of the SUT.
     */
    public static final String PROP_MUTE_SUT = "em.muteSUT";

    protected volatile Process process;

    private volatile boolean instrumentation;
    private volatile Thread processKillHook;
    private volatile Thread outputPrinter;
    private volatile StartupState outputPrinterState;
    private volatile Thread sutStartChecker;
    private volatile StartupState sutStartCheckerState;
    private volatile StartupState startupState;
    private volatile ServerController serverController;

    private static final class StartupState {
        private final CountDownLatch finished = new CountDownLatch(1);
        private volatile boolean initialized;
        private volatile StringBuffer errorBuffer;

        private void markInitialized() {
            initialized = true;
            errorBuffer = null;
            finished.countDown();
        }
    }

    /**
     * Command used to run java, when starting the SUT.
     * This might need to be overridden whea dealing with experiments
     * using different versions of Java (eg, 8 vs 11)
     */
    private volatile String javaCommand = "java";

    /**
     * Path on filesystem of where JaCoCo Agent jar file is located
     */
    private volatile String jaCoCoAgentLocation = "";

    /**
     * Path on filesystem of where JaCoCo CLI jar file is located
     */
    private volatile String jaCoCoCliLocation = "";

    /**
     * Destination file for JaCoCo
     */
    private volatile String jaCoCoOutputFile = "";

    /**
     * Port of JaCoCo agent server
     */
    private volatile int jaCoCoPort = 0;

    private volatile boolean needsJdk17Options = false;

    /**
     * Get full "java" command path based on it version.
     * It requires an environment variable in the form of JAVA_HOME_$version for that JDK.
     * Eg, for 17, this function would return the interpolation of: "$JAVA_HOME_17/bin/java".
     *
     * This is needed when spawning new processes that need to run specific versions of Java.
     */
    public static String getJavaCommandFromEnvironmentVariablesUsingJDK(int version){

        String env;
        if(version == 8){
            env = System.getenv("JAVA_HOME_8");
        } else if(version == 11){
            env = System.getenv("JAVA_HOME_11");
        } else if(version == 17){
            env = System.getenv("JAVA_HOME_17");
        } else if(version == 21){
            env = System.getenv("JAVA_HOME_21");
        } else if(version == 25){
            env = System.getenv("JAVA_HOME_25");
        } else {
            throw new IllegalArgumentException("Unrecognized/unsupported JDK version: " + version);
        }

        if(env == null || env.isEmpty()){
            throw new IllegalStateException("Didn't find any valid environment variable called JAVA_HOME_" + version);
        }

        return Paths.get(env,"bin/java").toAbsolutePath().toString();
    }



    public final ExternalSutController setJaCoCo(String jaCoCoAgentLocation, String jaCoCoCliLocation, String jaCoCoOutputFile, int port){
        this.jaCoCoAgentLocation = jaCoCoAgentLocation;
        this.jaCoCoCliLocation = jaCoCoCliLocation;
        this.jaCoCoOutputFile = jaCoCoOutputFile;
        this.jaCoCoPort = port;
        return this;
    }

    public int getWaitingSecondsForIncomingConnection() {
        return 20_000;
    }

    @Override
    public final void setupForGeneratedTest(){
        //In the past, we configured P6Spy here
    }

    /**
     * Unfortunately, the use of --add-opens in JDK 17+ has broken many things... :(
     * If you are using JDK 17 or above, you must set this to true
     * @param needsJdk17Options
     */
    public final void setNeedsOptionsForJdk17(boolean needsJdk17Options) {
        this.needsJdk17Options = needsJdk17Options;
    }

    /**
     * Use setNeedsOptionsForJdk17 instead
     */
    @Deprecated
    public final void setNeedsJdk17Options(boolean needsJdk17Options){
        setNeedsOptionsForJdk17(needsJdk17Options);
    }

    public final void setNeedsOptionsForJdk21(boolean needsJdk21Options){
        setNeedsOptionsForJdk17(needsJdk21Options); // no difference so far
    }

    public final void setNeedsOptionsForJdk25(boolean needsJdk25Options){
        setNeedsOptionsForJdk17(needsJdk25Options); // no difference so far
    }

    public final void setInstrumentation(boolean instrumentation) {
        this.instrumentation = instrumentation;
    }

    /**
     * @return the input parameters with which the system under test
     * should be started
     */
    public abstract String[] getInputParameters();

    /**
     * @return the JVM parameters (eg -X and -D) with which the system
     * under test should be started
     */
    public abstract String[] getJVMParameters();

    /**
     * @return the base URL of the running SUT, eg "http://localhost:8080".
     * Note: this value will likely depend on how getInputParameters() has
     * been implemented
     */
    public abstract String getBaseURL();


    /**
     * @return a String representing either a relative or absolute path
     * to the where the JAR of the system under test is located
     */
    public abstract String getPathToExecutableJar();


    /**
     *
     * @return a string subtext that should be present in the logs (std output)
     * of the system under test to check if the server is up and ready.
     * If there is the need to do something more sophisticated to check if the SUT has started,
     * then this method should be left returning null, and rather override the method isSUTInitialized()
     *
     */
    public abstract String getLogMessageOfInitializedServer();

    /**
     * a customized interface to implement for checking if the system under test is started.
     * by default (returning null), such check is performed based on messages in log.
     * @return Boolean representing if the system under test is up and ready.
     */
    public Boolean isSUTInitialized() {
        return null;
    }

    /**
     * @return how long (in seconds) we should wait at most to check if SUT is ready
     * and initialized (this related to the getLogMessageOfInitializedServer() method)
     */
    public abstract long getMaxAwaitForInitializationInSeconds();

    /**
     * If the SUT needs some third-party processes (eg a non-embedded database),
     * here they can be configured and started.
     * This method is going to be called before we start the SUT.
     */
    public abstract void preStart();


    /**
     * This method is going to be called after the SUT is started.
     */
    public abstract void postStart();


    /**
     * This method is going to be called before the SUT is stopped.
     */
    public abstract void preStop();


    /**
     * If the SUT needs some third-party processes (eg a non-embedded database),
     * here we can shut them down once the SUT has been stopped.
     */
    public abstract void postStop();

    //-------------------------------------------------------------

    public final ExternalSutController setJavaCommand(String command){
        if(command==null || command.isEmpty()){
            throw new IllegalArgumentException("Empty java command");
        }
        javaCommand = command;
        return this;
    }

    @Override
    public final String startSut() {

        SimpleLogger.info("Going to start the SUT");

        validateJarPath();

        preStart();

        /*
            the following thread is important to make sure that the external process is killed
            when current process ends
        */
        processKillHook = new Thread(() -> killProcess());
        Runtime.getRuntime().addShutdownHook(processKillHook);

        //we need a mechanism to wait until the SUT is ready
        StartupState starting = new StartupState();
        startupState = starting;


        List<String> command = new ArrayList<>();
        command.add(javaCommand);


        if (instrumentation) {
            if (serverController == null) {
                serverController = new ServerController();
            }
            int port = serverController.startServer();
            command.add("-D" + InputProperties.EXTERNAL_PORT_PROP + "=" + port);

            //this should had been setup in EMController
            String categories = System.getProperty(InputProperties.REPLACEMENT_CATEGORIES);
            if(categories!=null && !categories.isEmpty()) {
                command.add("-D"+InputProperties.REPLACEMENT_CATEGORIES+"="+categories);
            }

            String jarPath = JarAgentLocator.getAgentJarPath();
            if (jarPath == null) {
                throw new IllegalStateException("Cannot locate JAR file with EvoMaster Java Agent");
            }
            command.add("-javaagent:" + jarPath + "=" + getPackagePrefixesToCover());
        }

        for (String s : getJVMParameters()) {
            if (s != null) {
                String token = s.trim();
                if (!token.isEmpty()) {
                    command.add(token);
                }
            }
        }

        if(needsJdk17Options){
            Arrays.stream(InstrumentedSutStarter.JDK_17_JVM_OPTIONS.split(" ")).forEach(it ->
                    command.add(it)
            );
        }

        String toSkip = System.getProperty(Constants.PROP_SKIP_CLASSES);
        if(toSkip != null && !toSkip.isEmpty()){
            command.add("-D"+Constants.PROP_SKIP_CLASSES+"="+toSkip);
        }

        if (command.stream().noneMatch(s -> s.startsWith("-Xmx"))) {
            command.add("-Xmx2G");
        }
        if (command.stream().noneMatch(s -> s.startsWith("-Xms"))) {
            command.add("-Xms1G");
        }

        if(isUsingJaCoCo()){
            //command.add("-javaagent:"+jaCoCoLocation+"=destfile="+jaCoCoOutputFile+",append=false,dumponexit=true");
            command.add("-javaagent:"+ jaCoCoAgentLocation +"=output=tcpserver,port="+jaCoCoPort+",append=false,dumponexit=true");
            //tcpserver
        }

        command.add("-jar");
        command.add(getPathToExecutableJar());

        for (String s : getInputParameters()) {
            if (s != null) {
                String token = s.trim();
                if (!token.isEmpty()) {
                    command.add(token);
                }
            }
        }

        SimpleLogger.info("Going to start SUT with command:\n" + String.join(" ", command));

        // now start the process
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);

        try {
            process = builder.start();
        } catch (IOException e) {
            SimpleLogger.error("Failed to start external process", e);
            return null;
        }

        //this is not only needed for debugging, but also to check for when SUT is ready
        //startExternalProcessPrinter();
        checkSutInitialized();

        if (instrumentation && serverController != null) {
            boolean connected = serverController.waitForIncomingConnection(getWaitingSecondsForIncomingConnection());
            if (!connected) {
                SimpleLogger.error("Could not establish connection to retrieve code metrics");
                logStartupOutput(starting);
                stopSut();
                return null;
            }
        }

        //need to block until server is ready
        long timeout = getMaxAwaitForInitializationInSeconds();
        boolean completed;

        try {
            completed = starting.finished.await(timeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            SimpleLogger.error("Interrupted controller");
            stopSut();
            return null;
        }

        if(! completed){
            SimpleLogger.error("SUT has not started properly within " + timeout + " seconds");
            logStartupOutput(starting);
            stopSut();
            return null;
        }

        if (!isSutRunning()) {
            SimpleLogger.error("SUT started but then terminated. Likely a possible misconfiguration");
            logStartupOutput(starting);
            //note: actual process might still be running due to Java Agent we started
            stopSut();
            return null;
        }

        if (!starting.initialized) {
            //this could happen if SUT is hanging for some reason
            SimpleLogger.error("SUT is started but not initialized");
            logStartupOutput(starting);
            //note: actual process might still be running due to Java Agent we started
            stopSut();
            return null;
        }

        postStart();

        return getBaseURL();
    }

    private void logStartupOutput(StartupState starting) {
        StringBuffer output = starting.errorBuffer;
        if (output != null) {
            SimpleLogger.error("SUT output:\n" + output);
        }
    }

    @Override
    public final boolean isSutRunning() {
        return process != null && process.isAlive();
    }


    @Override
    public final void stopSut() {

        SimpleLogger.info("Going to stop the SUT");

        preStop();

        if (serverController != null) {
            serverController.closeServer();
        }
        killProcess();
        startupState = null;

        postStop();
    }

    @Override
    public final boolean isInstrumentationActivated() {
        return instrumentation && isConnectedToServerController();
    }

    public final boolean isConnectedToServerController(){
        return serverController != null && serverController.isConnectionOn();
    }

    @Override
    public final void newSearch() {
        if (isInstrumentationActivated()) {
            serverController.resetForNewSearch();
        }
    }

    @Override
    public final void newTestSpecificHandler() {
        if (isInstrumentationActivated()) {
            serverController.resetForNewTest();
        }

        //This is needed for hack in getAdditionalInfoList()
        //TODO possibly refactor
        InstrumentationController.resetForNewTest();
    }

    @Override
    public final List<TargetInfo> getTargetInfos(
            Collection<Integer> ids,
            boolean fullyCovered,
            boolean descriptiveIds) {
        checkInstrumentation();
        return serverController.getTargetsInfo(ids, fullyCovered, descriptiveIds);
    }



    @Override
    public final List<AdditionalInfo> getAdditionalInfoList(){
        checkInstrumentation();

        List<AdditionalInfo> info = serverController.getAdditionalInfoList();
        //taint on SQL would be done here in the controller, and not in the instrumented SUT
        List<AdditionalInfo> local = ExecutionTracer.exposeAdditionalInfoList();
        //so we need to merge results

        AdditionalInfo first = info.get(0);

        //TODO refactor currently action index is ignored in taint. see all issues in TaintAnalysis
        local.stream().flatMap(x -> x.getStringSpecializationsView().entrySet().stream())
                .forEach(p -> p.getValue().stream().forEach(s -> first.addSpecialization(p.getKey(), s)));

        return info;
    }

    @Override
    public BootTimeInfoDto getBootTimeInfoDto() {
        if(!isInstrumentationActivated()){
            return null;
        }
        return getBootTimeInfoDto(serverController.handleBootTimeObjectiveInfo());
    }

    @Override
    public final Long getObjectiveUpdateCount() {
        if (!isInstrumentationActivated()) {
            return null;
        }
        return serverController.getObjectiveUpdateCount();
    }

    @Override
    public final void newActionSpecificHandler(ActionDto dto) {
        if (isInstrumentationActivated()) {
            serverController.setAction(new Action(
                    dto.index,
                    dto.name,
                    dto.inputVariables,
                    dto.externalServiceMapping.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> new ExternalServiceMapping(e.getValue().remoteHostname, e.getValue().localIPAddress, e.getValue().signature, e.getValue().isActive))),
                    dto.localAddressMapping,
                    dto.skippedExternalServices.stream().map(e -> new ExternalService(e.hostname, e.port)).collect(Collectors.toList())
            ));
        }
    }

    @Override
    public final void newScheduleActionSpecificHandler(ScheduleTaskInvocationDto dto) {
        if (isInstrumentationActivated()) {

            List<String> inputVariables = new ArrayList<>();
            if (dto.requestParams != null && (!dto.requestParams.isEmpty())){
                inputVariables.addAll(dto.requestParams.stream().map(e-> e.stringValue).collect(Collectors.toList()));
            } else if (dto.requestParamsAsStrings != null){
                inputVariables.addAll(dto.requestParamsAsStrings);
            }

            serverController.setAction(new Action(
                    dto.index,
                    dto.taskName,
                    inputVariables,
                    // might handle external service later, then add empty collection for the moment.
                    new HashMap<>(),
                    new HashMap<>(),
                    new ArrayList<>()
            ));
        }
    }

    @Override
    public final UnitsInfoDto getUnitsInfoDto(){

        if(!isInstrumentationActivated()){
            return null;
        }

        UnitsInfoRecorder recorder = serverController.getUnitsInfoRecorder();
        // must be analyzed on SUT process, as here we have no access to SUT classes
        assert(recorder.areClassesAnalyzed());

        return getUnitsInfoDto(serverController.getUnitsInfoRecorder());
    }

    @Override
    public final void setKillSwitch(boolean b) {
        checkInstrumentation();

        serverController.setKillSwitch(b);
        ExecutionTracer.setKillSwitch(b);// store info locally as well, to avoid needing to do call to fetch current value
    }

    @Override
    public final void setExecutingInitSql(boolean executingInitSql) {
        checkInstrumentation();
        serverController.setExecutingInitSql(executingInitSql);
        // sync executingInitSql on the local ExecutionTracer
        ExecutionTracer.setExecutingInitSql(executingInitSql);
    }

    @Override
    public final void setExecutingInitMongo(boolean executingInitMongo) {
        checkInstrumentation();
        serverController.setExecutingInitMongo(executingInitMongo);
        // sync executingInitMongo on the local ExecutionTracer
        ExecutionTracer.setExecutingInitMongo(executingInitMongo);
    }

    @Override
    public final void setExecutingInitRedis(boolean executingInitRedis) {
        checkInstrumentation();
        serverController.setExecutingInitRedis(executingInitRedis);
        // sync executingInitRedis on the local ExecutionTracer
        ExecutionTracer.setExecutingInitRedis(executingInitRedis);
    }

    @Override
    public final void setExecutingInitDynamoDb(boolean executingInitDynamoDb) {
        checkInstrumentation();
        serverController.setExecutingInitDynamoDb(executingInitDynamoDb);
        // sync executingInitDynamoDb on the local ExecutionTracer
        ExecutionTracer.setExecutingInitDynamoDB(executingInitDynamoDb);
    }

    @Override
    public final void setExecutingInitCassandra(boolean executingInitCassandra) {
        checkInstrumentation();
        serverController.setExecutingInitCassandra(executingInitCassandra);
        // sync executingInitCassandra on the local ExecutionTracer
        ExecutionTracer.setExecutingInitCassandra(executingInitCassandra);
    }

    @Override
    public final void setExecutingInitNeo4j(boolean executingInitNeo4j) {
        checkInstrumentation();
        serverController.setExecutingInitNeo4j(executingInitNeo4j);
        // sync executingInitNeo4j on the local ExecutionTracer
        ExecutionTracer.setExecutingInitNeo4J(executingInitNeo4j);
    }

    @Override
    public final void setExecutingAction(boolean executingAction){
        checkInstrumentation();
        serverController.setExecutingAction(executingAction);
        // sync executingAction on the local ExecutionTracer
        ExecutionTracer.setExecutingAction(executingAction);
    }

    @Override
    public final void bootingSut(boolean bootingSut) {
        if(bootingSut && !isConnectedToServerController()){
            /*
                we cannot connect to server before SUT is started... but, once started,
                might already be too late to state that it is in booting phase.
                so, the default should be "booting".
             */
            return;
        }
        checkInstrumentation();
        serverController.setBootingSut(bootingSut);
        // sync on the local ExecutionTracer
        ObjectiveRecorder.setBooting(bootingSut);
    }

    @Override
    public final String getExecutableFullPath(){
        validateJarPath();

        //this might be relative
        String path = getPathToExecutableJar();

        return Paths.get(path).toAbsolutePath().toString();
    }

    @Override
    public final void getJvmDtoSchema(List<String> dtoNames) {
        if(!isInstrumentationActivated()){
            return;
        }
        serverController.extractSpecifiedDto(dtoNames);
    }

    //-----------------------------------------

    private boolean isUsingJaCoCo(){
        return !jaCoCoAgentLocation.isEmpty() && !jaCoCoOutputFile.isEmpty() && !jaCoCoCliLocation.isEmpty();
    }

    private void checkInstrumentation() {
        if (!isInstrumentationActivated()) {
            throw new IllegalStateException("Instrumentation is not active");
        }
    }

    private void validateJarPath() {

        String path = getPathToExecutableJar();
        if (!path.endsWith(".jar")) {
            throw new IllegalStateException("Invalid jar path does not end with '.jar': " + path);
        }

        if (!Files.exists(Paths.get(path))) {
            throw new IllegalArgumentException("File does not exist: " + path);
        }
    }

    private void killProcess() {
        try {
            Runtime.getRuntime().removeShutdownHook(processKillHook);
        } catch (Exception e) {
            /* do nothing. this can happen if shutdown is in progress */
        }

        if (process != null) {
            if(isUsingJaCoCo()){
                dumpJaCoCo();
                //attemptGracefulShutdown(process);
            }

            process.destroy();
            try {
                //be sure streamers are closed, otherwise process might hang on Windows
                process.getOutputStream().close();
                process.getInputStream().close();
                process.getErrorStream().close();
            } catch (Exception t) {
                SimpleLogger.error("Failed to close process stream: " + t.toString());
            }

            process = null;
        }
    }

    private void dumpJaCoCo(){
        try {
            Process dump = Runtime.getRuntime().exec(new String[]{
                    "java", "-jar", jaCoCoCliLocation, "dump", "--destfile", jaCoCoOutputFile, "--port", ""+jaCoCoPort});

            dump.waitFor(5, TimeUnit.SECONDS);
            if(dump.exitValue() > 0){
                SimpleLogger.error("Failed to dump JaCoCo report");
            }
        } catch (Exception e){
            SimpleLogger.error("Failed to dump JaCoCo report", e);
        }
    }

    /*
        Unfortunately this does NOT work on Windows :(
        TODO likely remove this function
     */
    private void attemptGracefulShutdown(Process process){

        //https://github.com/apache/nifi/blob/master/nifi-bootstrap/src/main/java/org/apache/nifi/bootstrap/util/OSUtils.java
        // also needs jna-platform in pom
        long pid = 42l; // TODO OSUtils.getProcessId(process);
        String killCommand = "kill -n 2 " + pid; //SIGINT

        boolean ok = false;
        String os = System.getProperty("os.name");
        try {
            Process killer;
            if (os.toLowerCase().contains("window")) {
                String path = System.getenv("PROGRAMFILES");
                path += "\\Git\\git-bash.exe";
                killer = Runtime.getRuntime().exec(new String[]{path, "-c", killCommand});
            } else {
                killer = Runtime.getRuntime().exec(killCommand);
            }
            killer.waitFor(3, TimeUnit.SECONDS);
            if(killer.exitValue() > 0){
                SimpleLogger.error("Failed to SIGINT the SUT");
                return;
            }
            ok = true;
        }catch (Exception e){
            SimpleLogger.error("Failed to SIGINT the SUT", e);
            return;
        }

        if(ok) {
            try {
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void checkSutInitialized(){
        Boolean started = isSUTInitialized();
        if (started != null){
            startSutStartChecker(started);
        }

        startExternalProcessPrinter(started == null);
    }

    private void startSutStartChecker(boolean started){
        StartupState starting = startupState;
        if (sutStartChecker == null || !sutStartChecker.isAlive() || sutStartCheckerState != starting) {
            sutStartCheckerState = starting;
            sutStartChecker = new Thread(()->{
                try {
                    while (startupState == starting && !started && !isSUTInitialized()) {
                        // perform a check every 2s
                        Thread.sleep(2000);
                    }
                    if (startupState == starting) {
                        starting.markInitialized();
                    }
                }catch (Exception e){
                    SimpleLogger.error("Failed to check ", e);
                }
            });
            sutStartChecker.start();
        }
    }

    protected void startExternalProcessPrinter(boolean checkSutInitializedWithLog) {
        StartupState starting = startupState;
        Process startingProcess = process;
        if (outputPrinter == null || !outputPrinter.isAlive() || outputPrinterState != starting) {
            outputPrinterState = starting;
            outputPrinter = new Thread(() -> {

                try {

                    boolean muted = Boolean.parseBoolean(System.getProperty(PROP_MUTE_SUT));

                    if (muted && !starting.initialized) {
                        starting.errorBuffer = new StringBuffer(4096);
                    }

                    Scanner scanner = new Scanner(new BufferedReader(
                            new InputStreamReader(startingProcess.getInputStream())));

                    while (scanner.hasNextLine()) {

                        String line = scanner.nextLine();
                        if (startupState != starting) {
                            return;
                        }

                        if(!muted) {
                            SimpleLogger.info("SUT: " + line);
                        } else {
                            StringBuffer output = starting.errorBuffer;
                            if (output != null) {
                                output.append(line).append("\n");
                            }
                        }

                        if (checkSutInitializedWithLog && line.contains(getLogMessageOfInitializedServer())){
                            starting.markInitialized();
                        }
                    }

                    /*
                        if we arrive here, it means the process has no more output.
                        this could happen if it was started with some misconfiguration, or
                        if it has been stopped
                     */
                    if (startupState != starting) {
                        return;
                    }
                    if (!starting.initialized) {
                        if (!startingProcess.isAlive()) {
                            SimpleLogger.warn("SUT was terminated before initialization. Exit code: " + startingProcess.exitValue());
                        } else {
                            SimpleLogger.warn("SUT is still alive, but its output was closed before" +
                                    " producing the initialization message.");
                        }
                    } else {
                        SimpleLogger.info("Process output has been closed");
                    }

                    starting.finished.countDown();

                } catch (Exception e) {
                    SimpleLogger.error("Failed to handle external process printer", e);
                }
            });

            outputPrinter.start();
        }
    }
}
