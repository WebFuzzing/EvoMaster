package org.evomaster.client.java.instrumentation.external;

import org.evomaster.client.java.instrumentation.*;
import org.evomaster.client.java.instrumentation.staticstate.UnitsInfoRecorder;
import org.evomaster.client.java.utils.SimpleLogger;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Objects;

/**
 * The SutController will start a TCP server, and the Agent in the external
 * SUT process will do a connection to it.
 * <br>
 * Note: the communications are extremely basic. Therefore, to avoid adding
 * unnecessary complexity to the Agent (which runs together with the SUT),
 * no REST or RMI is used here, just basic, old-style TCP raw connections
 * with serialized Java objects.
 */
public class ServerController {

    /*
        Note: for some reasons, different threads access this class, leading sometime to
        nasty StreamCorruptedException.
        Therefore, all public methods in this class are synchronized.
     */

    private ServerSocket server;
    private Socket socket;
    protected ObjectOutputStream out;
    protected ObjectInputStream in;

    /**
     * Descriptive id of each target to the numeric id the SUT gave it, as the SUT reported them. This
     * outlives the SUT process: when the SUT is restarted, the new process gets the same mapping, so it
     * keeps answering for the ids the EvoMaster core already knows.
     */
    private final Map<String, Integer> knownIds = new LinkedHashMap<>();

    /**
     * The reverse of {@link #knownIds}: numeric id to the descriptive id of its target. Used to detect a
     * numeric id being reported for two different targets.
     */
    private final Map<Integer, String> knownTargets = new LinkedHashMap<>();

    public synchronized int startServer() {

        closeServer();

        try {
            server = new ServerSocket(0);
            server.setSoTimeout(10_000);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        return server.getLocalPort();
    }


    public synchronized void closeServer() {
        if (server != null) {
            try {
                server.close();
                server = null;
                socket = null;
                in = null;
                out = null;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public synchronized boolean waitForIncomingConnection(int seconds) {

        try {
            socket = server.accept();
            socket.setSoTimeout(seconds);
            //essential, due to 40ms ack-delay in Linux (but no issue on Windows nor Mac)
            socket.setTcpNoDelay(true);
            out = new ObjectOutputStream(socket.getOutputStream());
            in = new ObjectInputStream(socket.getInputStream());

            out.writeObject(new LinkedHashMap<>(knownIds));
            out.reset();
            out.flush();

        } catch (InterruptedIOException e) {
            /*
                didn't get a response in time.
                This likely means that the SUT was not started
                with the Java Agent properly initialized
             */
            return false;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }

        return isConnectionOn();
    }

    public synchronized boolean isConnectionOn() {
        /*
            as the Java Agent is the one starting this communication, if we
            have the connection, then it necessarily means that it is working
         */
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    public synchronized boolean sendCommand(Command command) {
        return sendObject(command);
    }

    public synchronized boolean sendObject(Object obj) {
        if (!isConnectionOn()) {
            SimpleLogger.error("TCP connection is not on");
            return false;
        }

        try {
            out.writeObject(obj);
            out.reset(); //Note: this is critical, due to caching
        } catch (IOException e) {
            SimpleLogger.error("IO exception while sending object", e);
            return false;
        }

        return true;
    }

    public synchronized Object waitAndGetResponse() {
        if (!isConnectionOn()) {
            SimpleLogger.error("TCP connection is not on");
            return null;
        }

        try {
            return in.readObject();
        } catch (IOException e) {
            SimpleLogger.error("IO exception while waiting for response", e);
            return null;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized boolean sendAndExpectACK(Command command) {
        boolean sent = sendCommand(command);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return false;
        }

        return waitForAck();
    }

    public synchronized boolean sendWithDataAndExpectACK(Command command, Object data) {

        boolean sent = sendCommand(command);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return false;
        }

        sent = sendObject(data);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return false;
        }

        return waitForAck();

    }

    private boolean waitForAck() {
        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read ACK response");
            return false;
        }
        if (!Command.ACK.equals(response)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "an ACK"));
        }

        return true;
    }

    private String errorMsgExpectingResponse(Object response, String expectation) {

        String repMsg = response == null ? "NULL"
                : "an instance of type " + response.getClass()
                + " with value: " + response.toString();

        return "Invalid response."
                + " Expecting " + expectation
                + ", but rather received " + repMsg;
    }

    public synchronized boolean resetForNewSearch() {
        knownIds.clear();
        knownTargets.clear();
        return sendAndExpectACK(Command.NEW_SEARCH);
    }

    public boolean resetForNewTest() {
        return sendAndExpectACK(Command.NEW_TEST);
    }

    public boolean setAction(Action action) {
        return sendWithDataAndExpectACK(Command.ACTION_INDEX, action);
    }

    public boolean setKillSwitch(boolean b){
        return sendWithDataAndExpectACK(Command.KILL_SWITCH, b);
    }

    public boolean setExecutingInitSql(boolean executingInitSql) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_SQL, executingInitSql);
    }

    public boolean setExecutingInitMongo(boolean executingInitMongo) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_MONGO, executingInitMongo);
    }

    public boolean setExecutingInitRedis(boolean executingInitRedis) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_REDIS, executingInitRedis);
    }

    public boolean setExecutingInitNeo4j(boolean executingInitNeo4j) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_NEO4J, executingInitNeo4j);
    }

    public boolean setExecutingInitDynamoDb(boolean executingInitDynamoDb) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_DYNAMODB, executingInitDynamoDb);
    }

    public boolean setExecutingInitCassandra(boolean executingInitCassandra) {
        return sendWithDataAndExpectACK(Command.EXECUTING_INIT_CASSANDRA, executingInitCassandra);
    }

    public boolean setExecutingAction(boolean executingAction){
        return sendWithDataAndExpectACK(Command.EXECUTING_ACTION, executingAction);
    }

    public boolean setBootingSut(boolean isBooting){
        return sendWithDataAndExpectACK(Command.BOOTING_SUT, isBooting);
    }

//    public synchronized List<TargetInfo> getAllCoveredTargetsInfo() {
//        boolean sent = sendCommand(Command.ALL_COVERED_TARGETS_INFO);
//        if (!sent) {
//            SimpleLogger.error("Failed to send message");
//            return null;
//        }
//
//        Object response = waitAndGetResponse();
//        if (response == null) {
//            SimpleLogger.error("Failed to read response about all covered targets");
//            return null;
//        }
//
//        if (!(response instanceof List<?>)) {
//            throw new IllegalStateException(errorMsgExpectingResponse(response, "a List"));
//        }
//
//        return (List<TargetInfo>) response;
//    }

    public synchronized List<TargetInfo> getTargetsInfo(
            Collection<Integer> ids,
            boolean fullyCovered,
            boolean descriptiveIds
    ) {
        boolean sent = sendCommand(Command.TARGETS_INFO);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        TargetInfoRequestDto dto = new TargetInfoRequestDto();
        dto.ids = ids;
        dto.fullyCovered = fullyCovered;
        dto.descriptiveIds = descriptiveIds;

        if(! sendObject(dto)){
            SimpleLogger.error("Failed to send ids");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about covered targets");
            return null;
        }

        if (!(response instanceof List<?>)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a List"));
        }

        List<TargetInfo> infos = (List<TargetInfo>) response;
        recordIds(infos);
        return infos;
    }

    /**
     * Records the mapping of every target in [infos] that comes with both its numeric and descriptive id.
     */
    private void recordIds(List<TargetInfo> infos) {
        for (TargetInfo info : infos) {
            if (info == null || info.mappedId == null || info.descriptiveId == null) {
                continue;
            }
            Integer old = knownIds.put(info.descriptiveId, info.mappedId);
            if (old != null && !old.equals(info.mappedId)) {
                SimpleLogger.warn("Target " + info.descriptiveId + " changed its id from " + old + " to " + info.mappedId);
            }
            String oldTarget = knownTargets.put(info.mappedId, info.descriptiveId);
            if (oldTarget != null && !oldTarget.equals(info.descriptiveId)) {
                SimpleLogger.warn("Id " + info.mappedId + " moved from target " + oldTarget + " to " + info.descriptiveId);
            }
        }
    }

    public synchronized List<AdditionalInfo> getAdditionalInfoList() {

        boolean sent = sendCommand(Command.ADDITIONAL_INFO);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about additional info");
            return null;
        }

        if (!(response instanceof List<?>)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a List"));
        }

        return (List<AdditionalInfo>) response;
    }

    public synchronized BootTimeObjectiveInfo handleBootTimeObjectiveInfo() {

        boolean sent = sendCommand(Command.BOOT_TIME_INFO);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about Boot-time Objective Info");
            return null;
        }

        if (!(response instanceof BootTimeObjectiveInfo)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a List"));
        }

        return (BootTimeObjectiveInfo) response;
    }

    /**
     * Cheap enough to be polled every few milliseconds.
     *
     * @return how many times an objective was reached or improved in the SUT's current test,
     * or null if the agent could not be asked, or failed to answer
     */
    public synchronized Long getObjectiveUpdateCount() {

        boolean sent = sendCommand(Command.OBJECTIVE_UPDATE_COUNT);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about objective update count");
            return null;
        }

        if (!(response instanceof Long)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a Long"));
        }

        return (Long) response;
    }

    /**
     * Cheap enough to be polled every few milliseconds, as {@link #getObjectiveUpdateCount()}.
     *
     * @param address where the SUT receives messages from, eg a Kafka topic
     * @return what the SUT received from {@code address} in its current action, and how much of
     * it it is done with, or null if the agent could not be asked, or failed to answer
     */
    public synchronized MessageHandlingState getMessageHandlingState(String address) {

        Objects.requireNonNull(address);

        boolean sent = sendCommand(Command.MESSAGE_HANDLING_STATE);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        if (!sendObject(address)) {
            SimpleLogger.error("Failed to send address");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about message handling state");
            return null;
        }

        if (!(response instanceof MessageHandlingState)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a MessageHandlingState"));
        }

        return (MessageHandlingState) response;
    }

    public synchronized UnitsInfoRecorder getUnitsInfoRecorder(){

        boolean sent = sendCommand(Command.UNITS_INFO);
        if (!sent) {
            SimpleLogger.error("Failed to send message");
            return null;
        }

        Object response = waitAndGetResponse();
        if (response == null) {
            SimpleLogger.error("Failed to read response about units info");
            return null;
        }

        if (!(response instanceof UnitsInfoRecorder)) {
            throw new IllegalStateException(errorMsgExpectingResponse(response, "a UnitsInfoRecorder"));
        }

        return (UnitsInfoRecorder) response;
    }

    public boolean extractSpecifiedDto(List<String> dtoNames){
        return sendWithDataAndExpectACK(Command.EXTRACT_JVM_DTO, dtoNames);
    }
}
