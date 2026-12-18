package org.evomaster.client.java.instrumentation;

import org.evomaster.client.java.instrumentation.cassandra.CassandraTableMetadata;
import org.evomaster.client.java.instrumentation.dynamodb.DynamoDbCommand;
import org.evomaster.client.java.instrumentation.shared.StringSpecializationInfo;
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer;
import org.evomaster.client.java.utils.SimpleLogger;

import java.io.Serializable;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Besides code coverage, there can be additional info that we want
 * to collect at runtime when test cases are executed.
 */
public class AdditionalInfo implements Serializable {

    /**
     * At most how many of the messages the SUT emits in an action are kept.
     */
    public static final int MAX_EMITTED_MESSAGES = 100;

    /**
     * In REST APIs, it can happen that some query parameters do not
     * appear in the schema if they are indirectly accessed via
     * objects like WebRequest.
     * But we can track at runtime when such kind of objects are used
     * to access the query parameters
     */
    private final Set<String> queryParameters = new CopyOnWriteArraySet<>();


    /**
     * In REST APIs, it can happen that some HTTP headers do not
     * appear in the schema if they are indirectly accessed via
     * objects like WebRequest.
     * But we can track at runtime when such kind of objects are used
     * to access the query parameters
     */
    private final Set<String> headers = new CopyOnWriteArraySet<>();

    /**
     * Map from taint input name to string specializations for it
     */
    private final Map<String, Set<StringSpecializationInfo>> stringSpecializations = new ConcurrentHashMap<>();

    private static class StatementDescription implements Serializable{
        public final String line;
        public final String method;

        public StatementDescription(String line, String method) {
            this.line = line;
            this.method = method;
        }
    }

    /**
     * Keep track of the last executed statement done in the SUT.
     * But not in the third-party libraries, just the business logic of the SUT.
     * The statement is represented with a descriptive unique id, like the class name and line number.
     *
     * We need to use a stack to handle method call invocations, as we can know when a statement
     * starts, but not so easily when it ends.
     * For example:
     * foo(bar(), x.npe)
     * here, if x is null, we would end up wrongly marking the last line in bar() as last-statement,
     * whereas it should be the one for foo()
     *
     * Furthermore, we need a stack per execution thread, based on their name.
     */
    private final Map<String, Deque<StatementDescription>> lastExecutedStatementStacks = new ConcurrentHashMap<>();

    /**
     * To keep track of external service hosts called by the SUT.
     * When captured mock hostname will be empty, till the WireMock instance
     * initiated.
     */
    private final Set<ExternalServiceInfo> externalServices = new CopyOnWriteArraySet<>();

    private final Set<HostnameResolutionInfo> hostnameResolutionInfos = new CopyOnWriteArraySet<>();

    /**
     * info for external services which have been referred to the default setup (eg, specified ip and port)
     */
    private final Set<ExternalServiceInfo> employDefaultWM = new CopyOnWriteArraySet<>();

    /**
     * In case we pop all elements from stack, keep track of last one separately.
     */
    private StatementDescription noExceptionStatement = null;


    /**
     * Check if the business logic of the SUT (and not a third-party library) is
     * accessing the raw bytes of HTTP body payload (if any) directly
     */
    private boolean rawAccessOfHttpBodyPayload = false;


    /**
     * The name of all DTO that have been parsed (eg, with GSON and Jackson).
     * Note: the actual content of schema is queried separately.
     * Reasons: does not change (DTO classes are static), and quite expensive
     * to send at each action evaluation
     */
    private final Set<String> parsedDtoNames = new CopyOnWriteArraySet<>();

    private String lastExecutingThread = null;

    private final Set<ExecutedSqlCommand> executedSqlCommandData = new CopyOnWriteArraySet<>();

    private final Set<MongoFindCommand> mongoFindCommandData = new CopyOnWriteArraySet<>();

    private final Set<ExecutedCqlCommand> executedCqlCommandData = new CopyOnWriteArraySet<>();

    private final Set<Neo4JRunCommand> neo4JRunCommandData = new CopyOnWriteArraySet<>();

    private final Set<OpenSearchCommand> openSearchCommandData = new CopyOnWriteArraySet<>();

    private final Set<RedisCommand> redisCommandData = new CopyOnWriteArraySet<>();

    private final Set<DynamoDbCommand> dynamoDbInfoData = new CopyOnWriteArraySet<>();

    private final Set<MongoCollectionSchema> mongoCollectionSchemaData = new CopyOnWriteArraySet<>();

    private final Set<RedisHashSchema> redisHashSchemaData = new CopyOnWriteArraySet<>();

    private final Set<CassandraTableMetadata> cassandraTableMetadataData = new CopyOnWriteArraySet<>();

    /**
     * The messages the SUT handed to a broker client to publish, in order, up to
     * {@link #MAX_EMITTED_MESSAGES}.
     */
    private final List<EmittedMessage> emittedMessages = new CopyOnWriteArrayList<>();

    public Set<ExecutedSqlCommand> getSqlInfoData(){
        return Collections.unmodifiableSet(executedSqlCommandData);
    }

    public Set<MongoFindCommand> getMongoInfoData(){
        return Collections.unmodifiableSet(mongoFindCommandData);
    }

    public Set<ExecutedCqlCommand> getCqlInfoData(){
        return Collections.unmodifiableSet(executedCqlCommandData);
    }

    public Set<Neo4JRunCommand> getNeo4JInfoData(){
        return Collections.unmodifiableSet(neo4JRunCommandData);
    }

    public Set<OpenSearchCommand> getOpenSearchInfoData() {
        return Collections.unmodifiableSet(openSearchCommandData);
    }

    public Set<RedisCommand> getRedisCommandData(){
        return Collections.unmodifiableSet(redisCommandData);
    }

    public Set<DynamoDbCommand> getDynamoDbInfoData(){
        return Collections.unmodifiableSet(dynamoDbInfoData);
    }

    public Set<MongoCollectionSchema> getMongoCollectionTypeData(){
        return Collections.unmodifiableSet(mongoCollectionSchemaData);
    }

    public Set<RedisHashSchema> getRedisHashSchemaData(){
        return Collections.unmodifiableSet(redisHashSchemaData);
    }

    public Set<CassandraTableMetadata> getCassandraTableMetadataData(){
        return Collections.unmodifiableSet(cassandraTableMetadataData);
    }

    public void addSqlInfo(ExecutedSqlCommand info){
        executedSqlCommandData.add(info);
    }

    public void addMongoInfo(MongoFindCommand info){
        mongoFindCommandData.add(info);
    }

    public void addCqlInfo(ExecutedCqlCommand info){
        executedCqlCommandData.add(info);
    }

    public void addNeo4JInfo(Neo4JRunCommand info){
        neo4JRunCommandData.add(info);
    }

    public void addOpenSearchInfo(OpenSearchCommand info){
        openSearchCommandData.add(info);
    }

    public void addRedisCommand(RedisCommand info){
        redisCommandData.add(info);
    }

    public void addDynamoDbInfo(DynamoDbCommand info){
        dynamoDbInfoData.add(info);
    }

    public void addMongoCollectionType(MongoCollectionSchema mongoCollectionSchema){
        mongoCollectionSchemaData.add(mongoCollectionSchema);
    }

    public void addRedisHashType(RedisHashSchema redisHashSchema){
        redisHashSchemaData.add(redisHashSchema);
    }

    public void addCassandraTableMetadata(CassandraTableMetadata cassandraTableMetadata){
        cassandraTableMetadataData.add(cassandraTableMetadata);
    }

    public void addEmittedMessage(EmittedMessage message){
        Objects.requireNonNull(message);
        // The size check and insertion must be atomic across producer threads.
        synchronized (emittedMessages) {
            if (emittedMessages.size() < MAX_EMITTED_MESSAGES) {
                emittedMessages.add(message);
            }
        }
    }

    /**
     * @return the messages the SUT emitted, in the order it emitted them
     */
    public List<EmittedMessage> getEmittedMessagesView(){
        return Collections.unmodifiableList(emittedMessages);
    }

    public Set<String> getParsedDtoNamesView(){
        return Collections.unmodifiableSet(parsedDtoNames);
    }

    public void addParsedDtoName(String name){
        parsedDtoNames.add(name);
    }

    public boolean isRawAccessOfHttpBodyPayload() {
        return rawAccessOfHttpBodyPayload;
    }

    public void setRawAccessOfHttpBodyPayload(boolean rawAccessOfHttpBodyPayload) {
        this.rawAccessOfHttpBodyPayload = rawAccessOfHttpBodyPayload;
    }

    public void addSpecialization(String taintInputName, StringSpecializationInfo info){
        if(!ExecutionTracer.getTaintType(taintInputName).isTainted()){
            //this can happen in E2E where libraries used by "core" are instrumented (eg Kotlin)
            SimpleLogger.error("No valid taint input name for specialization: " + taintInputName);
            //throw new IllegalArgumentException();
            return;
        }
        Objects.requireNonNull(info);

        stringSpecializations.putIfAbsent(taintInputName, new CopyOnWriteArraySet<>());
        Set<StringSpecializationInfo> set = stringSpecializations.get(taintInputName);
        set.add(info);
    }

    public Map<String, Set<StringSpecializationInfo>> getStringSpecializationsView(){
        //note: this does not prevent modifying the sets inside it
        return Collections.unmodifiableMap(stringSpecializations);
    }

    public void addQueryParameter(String param){
        if(param != null && ! param.isEmpty()){
            queryParameters.add(param);
        }
    }

    public Set<String> getQueryParametersView(){
        return Collections.unmodifiableSet(queryParameters);
    }

    public void addHeader(String header){
        if(header != null && ! header.isEmpty()){
            headers.add(header);
        }
    }

    public Set<String> getHeadersView(){
        return Collections.unmodifiableSet(headers);
    }

    public String getLastExecutedStatement() {

//        if(lastExecutedStatementStacks.values().stream().allMatch(s -> s.isEmpty())){
        /*
            TODO: not super-sure about this... we could have several threads in theory, but hard to
            really say if the last one executing a statement of the SUT is always the one we are really
            interested into... would need to check if there are cases in which this is not the case
         */

        Deque<StatementDescription> stack = null;
        if(lastExecutingThread != null){
            stack = lastExecutedStatementStacks.get(lastExecutingThread);
        }

        if(lastExecutingThread == null || stack == null || stack.isEmpty()){
            if(noExceptionStatement == null){
                return null;
            }
            return noExceptionStatement.line;
        }

        StatementDescription current = stack.peek();
        if(current == null){
            //could happen due to multi-threading
            return null;
        }
        return current.line;
    }

    public void pushLastExecutedStatement(String lastLine, String lastMethod) {

        String key = getThreadIdentifier();
        lastExecutingThread = key;
        lastExecutedStatementStacks.putIfAbsent(key, new ConcurrentLinkedDeque<>());
        Deque<StatementDescription> stack = lastExecutedStatementStacks.get(key);

        noExceptionStatement = null;

        StatementDescription statement = new StatementDescription(lastLine, lastMethod);
        StatementDescription current = stack.peek();

        //if some method, then replace top of stack
        if(current != null && lastMethod.equals(current.method)){
            stack.pop();
        }

        stack.push(statement);
    }

    private String getThreadIdentifier() {
        return "" + Thread.currentThread().getId();
    }

    public void popLastExecutedStatement(){

        String key = getThreadIdentifier();
        Deque<StatementDescription> stack = lastExecutedStatementStacks.get(key);

        if(stack == null || stack.isEmpty()){
            //throw new IllegalStateException("[ERROR] EvoMaster: invalid stack pop on thread " + key);
            SimpleLogger.warn("EvoMaster instrumentation was left in an inconsistent state." +
                    " This could happen if you have threads executing business logic in your instrumented" +
                    " classes after an action is completed (e.g., an HTTP call)." +
                    " This is not a problem, as long as this warning appears only seldom in the logs.");
            /*
                This problem should not really happen in SpringBoot applications, but for example
                it does happen in LanguageTool, as it handles the HTTP connections manually in
                the business logic
             */
            return;
        }

        StatementDescription statementDescription = stack.pop();

        if(stack.isEmpty()){
            noExceptionStatement = statementDescription;
        }
    }

    public void addExternalService(ExternalServiceInfo hostInfo) {
        externalServices.add(hostInfo);
    }

    public void addHostnameInfo(HostnameResolutionInfo hostnameResolutionInfo) {
        hostnameResolutionInfos.add(hostnameResolutionInfo);
    }

    public Set<HostnameResolutionInfo> getHostnameInfos() {
        return Collections.unmodifiableSet(hostnameResolutionInfos);
    }

    public Set<ExternalServiceInfo> getExternalServices() {
        return Collections.unmodifiableSet(externalServices);
    }

    public void addEmployedDefaultWM(ExternalServiceInfo hostInfo) {
        employDefaultWM.add(hostInfo);
    }

    public Set<ExternalServiceInfo> getEmployedDefaultWM() {
        return Collections.unmodifiableSet(employDefaultWM);
    }

}
