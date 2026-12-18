package org.evomaster.client.java.controller.internal;

import org.evomaster.client.java.controller.api.ControllerConstants;
import org.evomaster.client.java.controller.api.Formats;
import org.evomaster.client.java.controller.api.dto.*;
import org.evomaster.client.java.controller.api.dto.database.operations.*;
import org.evomaster.client.java.controller.api.dto.problem.*;
import org.evomaster.client.java.controller.api.dto.problem.asyncapi.AsyncApiReplyDto;
import org.evomaster.client.java.controller.api.dto.problem.param.DeriveParamResponseDto;
import org.evomaster.client.java.controller.api.dto.problem.param.DerivedParamChangeReqDto;
import org.evomaster.client.java.controller.api.dto.problem.param.RestDerivedParamDto;
import org.evomaster.client.java.controller.api.dto.problem.rpc.ScheduleTaskInvocationsDto;
import org.evomaster.client.java.controller.api.dto.problem.rpc.ScheduleTaskInvocationsResult;
import org.evomaster.client.java.controller.cassandra.insertions.CassandraScriptRunner;
import org.evomaster.client.java.controller.dynamodb.ReflectionBasedDynamoDbClient;
import org.evomaster.client.java.controller.mongo.MongoScriptRunner;
import org.evomaster.client.java.controller.problem.*;
import org.evomaster.client.java.controller.problem.rpc.schema.LocalAuthSetupSchema;
import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jEntityDto;
import org.evomaster.client.java.controller.api.dto.database.neo4j.Neo4jExistingDataDto;
import org.evomaster.client.java.controller.internal.db.neo4j.Neo4jUniqueKeyReader;
import org.evomaster.client.java.controller.neo4j.Neo4jScriptRunner;
import org.evomaster.client.java.controller.neo4j.ReflectionBasedNeo4jClient;
import org.evomaster.client.java.controller.neo4j.data.Neo4jGraph;
import org.evomaster.client.java.controller.redis.RedisCommandExecutor;
import org.evomaster.client.java.controller.redis.ReflectionBasedRedisClient;
import org.evomaster.client.java.instrumentation.AdditionalInfo;
import org.evomaster.client.java.instrumentation.EmittedMessage;
import org.evomaster.client.java.instrumentation.InputProperties;
import org.evomaster.client.java.instrumentation.TargetInfo;
import org.evomaster.client.java.instrumentation.shared.StringSpecializationInfo;
import org.evomaster.client.java.instrumentation.staticstate.ExecutionTracer;
import org.evomaster.client.java.sql.QueryResult;
import org.evomaster.client.java.sql.SqlScriptRunner;
import org.evomaster.client.java.utils.SimpleLogger;
import org.glassfish.jersey.internal.util.Producer;

import javax.servlet.http.HttpServletRequest;
import javax.ws.rs.*;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Collectors;

/**
 * Note: usually a RESTful webservice would be stateless.
 * Here, however, we have state. Reason is that we need it,
 * and the only client is the EvoMaster process. Furthermore,
 * the code of the controller should be as simple as possible,
 * as we might need to re-implement it in different languages.
 */
@Path("")
@Produces(Formats.JSON_V1)
public class EMController {

    /**
     * WARNING: make sure to call this inside a noKillSwitch
     */
    private final SutController sutController;

    /**
     * Keep track of the ID of last executed SQL command.
     * This is done to avoid repeating the same command (even if in a POST,
     * it could happen due to bugs in Jersey)
     */
    private volatile Integer lastSqlCommandId = null;

    private String baseUrlOfSUT;

    /**
     * Keeps an AsyncAPI action open after the driver has published it, as the core asks.
     */
    private final AsyncApiSettle asyncApiSettle;

    /**
     * Keep track of all host:port clients connect so far.
     * This is the mainly done for debugging, to check that we are using
     * a single TCP connection, instead of creating new ones at each request.
     * <p>
     * However, we want to check it only during testing
     */
    private static final Set<String> connectedClientsSoFar = new CopyOnWriteArraySet<>();

    private static final String htmlWarning =
            //ah! the beauty and elegance of Java when one just wants read a text resource as a string...
            new Scanner(EMController.class.getResourceAsStream("/warning.html"), "UTF-8").useDelimiter("\\A").next();

    public EMController(SutController sutController) {
        this(sutController, new AsyncApiSettle());
    }

    /**
     * Only for tests, to wait on a clock they control.
     */
    EMController(SutController sutController, AsyncApiSettle asyncApiSettle) {
        this.sutController = Objects.requireNonNull(sutController);
        this.asyncApiSettle = Objects.requireNonNull(asyncApiSettle);
    }

    private boolean trackRequestSource(HttpServletRequest request) {
        String source = request.getRemoteAddr() + ":" + request.getRemotePort();
        connectedClientsSoFar.add(source);
        return true;
    }

    /**
     * Only used for debugging/testing
     *
     * @return host:port of all clients connected so far
     */
    public static Set<String> getConnectedClientsSoFar() {
        return connectedClientsSoFar;
    }

    /**
     * Only used debugging/testing
     */
    public static void resetConnectedClientsSoFar() {
        connectedClientsSoFar.clear();
    }

    private static String removePrefix(String s, String prefix) {
        if (s != null && prefix != null && s.startsWith(prefix)) {
            return s.substring(prefix.length());
        }
        return s;
    }

    @Path("/")
    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response getWarning() {
        return Response.status(400).entity(htmlWarning).build();
    }


    /**
     * This is tricky, and mainly an issue when dealing with embedded driver, where the kill-switch
     * could impact when calling Driver methods using the SUT (eg, ctx.isRunning()).
     */
    private <T> T noKillSwitch(Producer<T> lambda) {
        boolean previous = ExecutionTracer.isKillSwitch();
        ExecutionTracer.setKillSwitch(false);
        T t = lambda.call();
        ExecutionTracer.setKillSwitch(previous);
        return t;
    }

    private void noKillSwitch(Runnable lambda) {
        boolean previous = ExecutionTracer.isKillSwitch();
        ExecutionTracer.setKillSwitch(false);
        lambda.run();
        ExecutionTracer.setKillSwitch(previous);
    }

    private void noKillSwitchForceCheck(Runnable lambda) {
        /*
            Note: bit tricky for External. the calls on ExecutionTracer would have
            no impact, only those on sutController. it is needed for when driver communicates
            with SUT as part of driver operations, eg reset/seed state via an API call, which is
            done for example in Proxyprint. But for all other cases, it can be just an unnecessary
            overhead.
         */

        boolean previous = ExecutionTracer.isKillSwitch();
        sutController.setKillSwitch(false);
        lambda.run();
        sutController.setKillSwitch(previous);
    }

    @Path(ControllerConstants.INFO_SUT_PATH)
    @GET
    public Response getSutInfo(@Context HttpServletRequest httpServletRequest) {

        // this should be false when requesting SutInfo
        assert !ExecutionTracer.isExecutingAction();

        String connectionHeader = httpServletRequest.getHeader("Connection");
        if (connectionHeader == null
                || !connectionHeader.equalsIgnoreCase("keep-alive")) {
            return Response.status(400).entity(WrappedResponseDto
                    .withError("Requests should always contain a 'Connection: keep-alive'")).build();
        }

        assert trackRequestSource(httpServletRequest);

        if (!noKillSwitch(() -> sutController.verifySqlConnection())) {
            String msg = "SQL drivers are misconfigured. You must use a 'p6spy' wrapper when you " +
                    "run the SUT. For example, a database connection URL like 'jdbc:h2:mem:testdb' " +
                    "should be changed into 'jdbc:p6spy:h2:mem:testdb'. " +
                    "See documentation on how to configure P6Spy.";
            SimpleLogger.error(msg);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        SutInfoDto dto = new SutInfoDto();
        ProblemInfo info;

        try {
            dto.isSutRunning = noKillSwitch(() -> sutController.isSutRunning());
            dto.baseUrlOfSUT = baseUrlOfSUT;
            dto.infoForAuthentication = noKillSwitch(() -> sutController.getInfoForAuthentication());
            dto.sqlSchemaDto = noKillSwitch(() -> sutController.getSqlDatabaseSchema());
            dto.defaultOutputFormat = noKillSwitch(() -> sutController.getPreferredOutputFormat());
            dto.employSmartNeo4jClean = noKillSwitch(() -> sutController.employSmartNeo4jClean());
            info = noKillSwitch(() -> sutController.getProblemInfo());
            dto.bootTimeInfoDto = noKillSwitch(() -> sutController.getBootTimeInfoDto());
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        if (info == null) {
            String msg = "Undefined problem type in the EM Controller";
            SimpleLogger.error(msg);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        List<ExternalServiceDto> servicesToNotMock = info.getServicesToNotMock().stream()
                .map(s -> new ExternalServiceDto() {{
                    hostname = s.getHostname();
                    port = s.getPort();
                }})
                .collect(Collectors.toList());

        if (info instanceof RestProblem) {
            RestProblem rp = (RestProblem) info;
            dto.restProblem = new RestProblemDto();
            dto.restProblem.openApiUrl = rp.getOpenApiUrl();
            dto.restProblem.endpointsToSkip = rp.getEndpointsToSkip();
            dto.restProblem.openApiSchema = rp.getOpenApiSchema();
            dto.restProblem.servicesToNotMock = servicesToNotMock;
            dto.restProblem.derivedParams = rp.getDerivedParams().stream()
                    .map(p -> new RestDerivedParamDto(){{
                        paramName = p.paramName;
                        context = p.context.toString();
                        endpointPaths = p.endpointPaths;
                        order = p.order;
                    }})
                    .collect(Collectors.toList());

        } else if (info instanceof GraphQlProblem) {
            GraphQlProblem p = (GraphQlProblem) info;
            dto.graphQLProblem = new GraphQLProblemDto();
            dto.graphQLProblem.endpoint = removePrefix(p.getEndpoint(), baseUrlOfSUT);
            dto.graphQLProblem.servicesToNotMock = servicesToNotMock;

        } else if (info instanceof RPCProblem) {
            try {
                dto.rpcProblem = noKillSwitch(() -> sutController.extractRPCProblemDto(dto.isSutRunning));
                dto.rpcProblem.servicesToNotMock = servicesToNotMock;

                // send the recorded error msg to core in order to show the problem during startup
                dto.errorMsg = SimpleLogger.getRecordedErrorMsg();
            } catch (RuntimeException e) {
                String msg = e.getMessage();
                SimpleLogger.error(msg, e);
                return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
            }
        } else if (info instanceof AsyncApiProblem) {
            AsyncApiProblem p = (AsyncApiProblem) info;
            dto.asyncApiProblem = new AsyncApiProblemDto();
            dto.asyncApiProblem.schemaLocation = p.getSchemaLocation();
            dto.asyncApiProblem.schemaText = p.getSchemaText();
            dto.asyncApiProblem.servicesToNotMock = servicesToNotMock;

        } else if(info instanceof WebProblem){
            WebProblem p = (WebProblem) info;
            dto.webProblem = new WebProblemDto();
            dto.webProblem.urlPathOfStartingPage = p.getUrlPathOfStartingPage();
            dto.webProblem.servicesToNotMock = servicesToNotMock;
        } else {
            String msg = "Unrecognized problem type: " + info.getClass().getName();
            SimpleLogger.error(msg);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        dto.unitsInfoDto = noKillSwitch(() -> sutController.getUnitsInfoDto());
        if (dto.unitsInfoDto == null) {
            String msg = "Failed to extract units info";
            SimpleLogger.error(msg);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        return Response.status(200).entity(WrappedResponseDto.withData(dto)).build();
    }

    @Path(ControllerConstants.CONTROLLER_INFO)
    @GET
    public Response getControllerInfoDto(@Context HttpServletRequest httpServletRequest,
                                         @QueryParam(ControllerConstants.METHOD_REPLACEMENT_CATEGORIES) String methodReplacementCategories) {

        //as the controller methods here might load classes, we need to handle this immediately
        if (methodReplacementCategories != null && !methodReplacementCategories.isEmpty()) {
            System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, methodReplacementCategories);
        }

        assert trackRequestSource(httpServletRequest);

        ControllerInfoDto dto = new ControllerInfoDto();
        dto.fullName = noKillSwitch(() -> sutController.getClass().getName());
        dto.isInstrumentationOn = noKillSwitch(() -> sutController.isInstrumentationActivated());
        dto.executableFullPath = noKillSwitch(() -> sutController.getExecutableFullPath());

        return Response.status(200).entity(WrappedResponseDto.withData(dto)).build();
    }

    @Path(ControllerConstants.NEW_SEARCH)
    @POST
    public Response newSearch(@Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        lastSqlCommandId = null;

        noKillSwitch(() -> sutController.newSearch());

        return Response.status(201).entity(WrappedResponseDto.withNoData()).build();
    }


    @Path(ControllerConstants.POST_SEARCH_ACTION)
    @POST
    @Consumes(Formats.JSON_V1)
    public Response postSearchAction(PostSearchActionDto dto, @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {
            noKillSwitch(() -> sutController.postSearchAction(dto));
        } catch (RuntimeException e) {
            String msg = "Failed to process post actions after search:" + e.getMessage();
            SimpleLogger.error(msg);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        return Response.status(201).entity(WrappedResponseDto.withNoData()).build();
    }


    @Path(ControllerConstants.RUN_SUT_PATH)
    @PUT
    @Consumes(Formats.JSON_V1)
    public Response runSut(SutRunDto dto, @Context HttpServletRequest httpServletRequest) {

        if (dto != null) {
            /*
                As this has impact on instrumentation, must be done ASAP
             */
            if (dto.methodReplacementCategories != null && !dto.methodReplacementCategories.isEmpty()) {
                System.setProperty(InputProperties.REPLACEMENT_CATEGORIES, dto.methodReplacementCategories);
            }
        }

        assert trackRequestSource(httpServletRequest);

        /*
            If start/stop the SUT, we want to disable the killSwitch.
            The reason is it might be on from previous run, and, in such case,
            until we run a first test it would crash the SUT... eg when retrieving
            OpenAPI/GraphQL schema.

            TODO: likely all the noKillSwitch calls here are redundant
         */
        ExecutionTracer.setKillSwitch(false);
        if (sutController.isSutRunning()) {
            sutController.setKillSwitch(false);
        }

        try {
            if (dto.run == null) {
                String msg = "Invalid JSON: 'run' field is required";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            boolean sqlHeuristics = dto.calculateSqlHeuristics != null && dto.calculateSqlHeuristics;
            boolean sqlExecution = dto.extractSqlExecutionInfo != null && dto.extractSqlExecutionInfo;
            boolean advancedHeuristics = dto.advancedHeuristics != null && dto.advancedHeuristics;

            noKillSwitch(() -> sutController.enableComputeSqlHeuristicsOrExtractExecution(sqlHeuristics, sqlExecution, advancedHeuristics));

            boolean doReset = dto.resetState != null && dto.resetState;

            synchronized (this) {

                if (!dto.run) {
                    if (doReset) {
                        String msg = "Invalid JSON: cannot reset state and stop service at same time";
                        SimpleLogger.warn(msg);
                        return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
                    }

                    //if on, we want to shut down the server
                    if (noKillSwitch(() -> sutController.isSutRunning())) {
                        noKillSwitch(() -> sutController.stopSut());
                        baseUrlOfSUT = null;
                    }

                } else {
                    /*
                        If SUT is not up and running, let's start it
                     */
                    if (!noKillSwitch(() -> sutController.isSutRunning())) {
                        noKillSwitch(() -> sutController.bootingSut(true));
                        baseUrlOfSUT = noKillSwitch(() -> sutController.startSut());
                        noKillSwitch(() -> sutController.bootingSut(false));
                        if (baseUrlOfSUT == null) {
                            //there has been an internal failure in starting the SUT
                            String msg = "Internal failure: cannot start SUT based on given configuration";
                            SimpleLogger.warn(msg);
                            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
                        }
                        noKillSwitch(() -> sutController.initSqlHandler());
                        noKillSwitch(() -> sutController.registerOrExecuteInitSqlCommandsIfNeeded(true));
                        noKillSwitch(() -> sutController.initMongoHandler());
                        noKillSwitch(() -> sutController.initNeo4jHandler());
                        noKillSwitch(() -> sutController.initOpenSearchHandler());
                        noKillSwitch(() -> sutController.initRedisHandler());
                        noKillSwitch(() -> sutController.initDynamoDbHandler());
                        noKillSwitch(() -> sutController.initCassandraHandler());
                    } else {
                        //TODO as starting should be blocking, need to check
                        //if initialized, and wait if not
                        noKillSwitch(() -> sutController.bootingSut(false));
                    }

                    /*
                        regardless of where it was running or not, need to reset state.
                        this is controlled by a boolean, although most likely we ll always
                        want to do it
                     */
                    if (dto.resetState != null && dto.resetState) {
                        try {
                            // clean db with accessed tables
                            noKillSwitchForceCheck(() -> sutController.cleanAccessedTables());
                            noKillSwitchForceCheck(() -> sutController.resetNeo4jDatabase());

                            if (dto.resetCustomizedMethodForMockObject != null && dto.resetCustomizedMethodForMockObject){
                                noKillSwitch(()-> sutController.resetCustomizedMethodForMockObject());
                            }

                            /*
                                This should not fail... but, as it is user code, it might fail...
                                When it does, it is a major issue, as it can leave the system in
                                an inconsistent state for the following fitness evaluations.
                                So, we always force a newTest, even when reset fails.

                                TODO: a current problem is in Proxyprint, in which after REST calls
                                it seems there are locks on the DB (this might happen if a transaction
                                is started but then not committed). Ideally, in the reset of DBs we should
                                force all lock releases, and possibly point any left lock as a potential bug
                             */
                            noKillSwitchForceCheck(() -> sutController.resetStateOfSUT());
                        } finally {
                            noKillSwitch(() -> sutController.newTest());
                        }
                    }

                    /*
                        Note: here even if we start the SUT, the starting of a "New Search"
                        cannot be done here, as in this endpoint we also deal with the reset
                        of state. When we reset state for a new test run, we do not want to
                        reset all the other data regarding the whole search
                     */
                }
            }
        } catch (RuntimeException e) {
            /*
                FIXME: ideally, would not need to do a try/catch on each single endpoint,
                as could configure Jetty/Jackson to log all errors.
                But even after spending hours googling it, haven't managed to configure it
             */

            String msg = e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
    }


    /**
     * Return the coverage of the test executed so far, plus the extra heuristics.
     *
     * <p>
     * This is kept as the compatibility form of the endpoint. EvoMaster Core no longer calls it:
     * it uses the POST variant below, because the ids of the targets do not always fit in a URI.
     * It is still part of the public contract of the Driver, though, and is what any Core older
     * than this change talks to. It is also the only form usable by hand, eg with curl, to inspect
     * a running Driver.
     * </p>
     *
     * <p>
     * Both forms share the exact same logic: see {@link #computeTestResults}.
     * </p>
     */
    @Path(ControllerConstants.TEST_RESULTS)
    @GET
    public Response getTestResults(
            /**
             * List of ids of targets to return fitness score for.
             * If none specified, return everything.
             * If a target was seen for first time, it is returned even if
             * not asked for.
             *
             * Note: on a large search there can be thousands of them, and they would not fit
             * in the URI. Use the POST variant of this endpoint in that case.
             */
            @QueryParam("ids")
            @DefaultValue("")
            String idList,
            @QueryParam("killSwitch") @DefaultValue("false")
            boolean killSwitch,
            /**
             * Only return fitness scores for targets that are fully covered (ie, fitness equal to 1.0)
             */
            @QueryParam("fullyCovered") @DefaultValue("false")
            boolean fullyCovered,
            /**
             * By default, to reduced bandwidth, ids are sent numerically, and not by they full descriptive
             * string representation (unless it is first time they are seen).
             */
            @QueryParam("descriptiveIds") @DefaultValue("false")
            boolean descriptiveIds,
            @QueryParam("queryFromDatabase") @DefaultValue("true")
            boolean queryFromDatabase,
            @Context HttpServletRequest httpServletRequest) {

        prepareForTestResults(httpServletRequest);

        Set<Integer> ids;
        if(idList != null && !idList.isEmpty()) {
            try {
                ids = Arrays.stream(idList.split(","))
                        .filter(s -> !s.trim().isEmpty())
                        .map(Integer::parseInt)
                        .collect(Collectors.toSet());
            } catch (NumberFormatException e) {
                String msg = "Invalid parameter 'ids': " + e.getMessage();
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }
        } else {
            ids = null;
        }

        return computeTestResults(ids, killSwitch, fullyCovered, descriptiveIds, queryFromDatabase);
    }

    /**
     * Same as the GET variant, but with the ids of the targets in the body payload instead of
     * in the URI. This is the form EvoMaster Core uses.
     *
     * <p>
     * A search can easily end up asking for thousands of targets at once. Their ids do not fit
     * in the request line: Jetty rejects with a 414 anything above 8192 bytes, well before the
     * request reaches this class. Sending them in the body has no such limit.
     * </p>
     *
     * <p>
     * A POST for what is a read is not great REST, but there is no alternative: a GET carrying a
     * body cannot be sent by the HTTP client in use (the JDK rewrites the method to POST on its
     * own as soon as anything is written to the connection).
     * </p>
     *
     * @param idList the ids of the targets to return fitness score for. As in the GET variant,
     *               an empty (or missing) list means "return everything".
     */
    @Path(ControllerConstants.TEST_RESULTS)
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response getTestResultsWithIdsInBody(
            List<Integer> idList,
            @QueryParam("killSwitch") @DefaultValue("false")
            boolean killSwitch,
            @QueryParam("fullyCovered") @DefaultValue("false")
            boolean fullyCovered,
            @QueryParam("descriptiveIds") @DefaultValue("false")
            boolean descriptiveIds,
            @QueryParam("queryFromDatabase") @DefaultValue("true")
            boolean queryFromDatabase,
            @Context HttpServletRequest httpServletRequest) {

        prepareForTestResults(httpServletRequest);

        /*
            An empty list must mean "all targets", exactly like an empty 'ids' query parameter
            does in the GET variant. Passing an empty set here instead of null would silently
            return no target at all.
         */
        Set<Integer> ids = (idList == null || idList.isEmpty()) ? null : new HashSet<>(idList);

        return computeTestResults(ids, killSwitch, fullyCovered, descriptiveIds, queryFromDatabase);
    }

    private void prepareForTestResults(HttpServletRequest httpServletRequest) {

        // notify that actions execution is done.
        noKillSwitch(() -> sutController.setExecutingAction(false));

        assert trackRequestSource(httpServletRequest);
    }

    private static EmittedMessageDto toDto(EmittedMessage message) {
        EmittedMessageDto dto = new EmittedMessageDto();
        dto.address = message.getAddress();
        dto.payload = message.getPayload();
        dto.payloadTruncated = message.isPayloadTruncated();
        dto.payloadType = message.getPayloadType();
        return dto;
    }

    private Response computeTestResults(
            Set<Integer> ids,
            boolean killSwitch,
            boolean fullyCovered,
            boolean descriptiveIds,
            boolean queryFromDatabase) {

        try {
            List<TargetInfo> targetInfos = noKillSwitch(() -> sutController.getTargetInfos(ids, fullyCovered, descriptiveIds));
            if (targetInfos == null) {
                String label = "all";
                if(ids != null){
                    label = ""+ ids.size();
                }
                String msg = "Failed to collect target information for " + label + " ids";
                SimpleLogger.error(msg);
                return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
            }


            TestResultsDto dto = new TestResultsDto();

            targetInfos.forEach(t -> {
                TargetInfoDto info = new TargetInfoDto();
                info.id = t.mappedId;
                info.value = t.value;
                info.descriptiveId = t.descriptiveId;
                info.actionIndex = t.actionIndex;

                dto.targets.add(info);
            });

            //if we want just info on covered targets, don't add extra info...
            //however, it was problematic, as such info was used in different ways around the codebase...
            //so put back only if major performance issue, an track down each usage of each piece of info
//            if(!allCovered) {

            /*
                Note: it is important that extra is computed before AdditionalInfo,
                as heuristics on SQL might add new entries to String specializations
             */
                dto.extraHeuristics = noKillSwitch(() -> sutController.getExtraHeuristics(queryFromDatabase));

                List<AdditionalInfo> additionalInfos = noKillSwitch(() -> sutController.getAdditionalInfoList());
                if (additionalInfos != null) {
                    additionalInfos.forEach(a -> {
                        AdditionalInfoDto info = new AdditionalInfoDto();
                        info.queryParameters = new HashSet<>(a.getQueryParametersView());
                        info.headers = new HashSet<>(a.getHeadersView());
                        info.lastExecutedStatement = a.getLastExecutedStatement();
                        info.rawAccessOfHttpBodyPayload = a.isRawAccessOfHttpBodyPayload();
                        info.parsedDtoNames = new HashSet<>(a.getParsedDtoNamesView());
                        info.hostnameResolutionInfoDtos = a.getHostnameInfos().stream()
                                .map(hn -> new HostnameResolutionInfoDto(
                                        hn.getHostname(),
                                        hn.getResolvedAddress()
                                ))
                                .collect(Collectors.toList());
                        info.externalServices = a.getExternalServices().stream()
                                .map(es -> new ExternalServiceInfoDto(
                                        es.getProtocol(),
                                        es.getHostname(),
                                        es.getRemotePort()
                                ))
                                .collect(Collectors.toList());
                        info.employedDefaultWM = a.getEmployedDefaultWM().stream().map(
                                des -> new ExternalServiceInfoDto(
                                        des.getProtocol(),
                                        des.getHostname(),
                                        des.getRemotePort()
                                )
                        ).collect(Collectors.toList());
                        info.emittedMessages = a.getEmittedMessagesView().stream()
                                .map(EMController::toDto)
                                .collect(Collectors.toList());
                        info.stringSpecializations = new LinkedHashMap<>();
                        for (Map.Entry<String, Set<StringSpecializationInfo>> entry :
                                a.getStringSpecializationsView().entrySet()) {

                            assert !entry.getValue().isEmpty();

                            List<StringSpecializationInfoDto> list = entry.getValue().stream()
                                    .map(it -> new StringSpecializationInfoDto(
                                            it.getStringSpecialization().toString(),
                                            it.getValue(),
                                            it.getType().toString()))
                                    .collect(Collectors.toList());

                            info.stringSpecializations.put(entry.getKey(), list);
                        }

                        dto.additionalInfoList.add(info);
                    });
                } else {
                    String msg = "Failed to collect additional info";
                    SimpleLogger.error(msg);
                    return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
                }
//            }
//        else {
//                // there is still some data that we need during minimization
//                List<AdditionalInfo> additionalInfos = noKillSwitch(() -> sutController.getAdditionalInfoList());
//                if (additionalInfos != null) {
//                    additionalInfos.forEach(a -> {
//                        AdditionalInfoDto info = new AdditionalInfoDto();
//                        info.lastExecutedStatement = a.getLastExecutedStatement();
//                        dto.additionalInfoList.add(info);
//                    });
//                }
//            }

            if (killSwitch) {
                sutController.setKillSwitch(true);
            }

            return Response.status(200).entity(WrappedResponseDto.withData(dto)).build();

        } catch (RuntimeException e) {
            /*
                FIXME: ideally, would not need to do a try/catch on each single endpoint,
                as could configure Jetty/Jackson to log all errors.
                But even after spending hours googling it, haven't managed to configure it
             */

            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }
    }


    @Path(ControllerConstants.SCHEDULE_TASKS_COMMAND)
    @Consumes(MediaType.APPLICATION_JSON)
    @POST
    public Response scheduleTasksCommand(
            ScheduleTaskInvocationsDto command,
            @QueryParam("killSwitch") @DefaultValue("false")
            boolean killSwitch,
            @QueryParam("queryFromDatabase")
            @DefaultValue("true")
            boolean queryFromDatabase,
            @Context HttpServletRequest httpServletRequest) {

        ScheduleTaskInvocationsResult responseDto = new ScheduleTaskInvocationsResult();

        if (command.tasks != null && !command.tasks.isEmpty()){ // handle schedule task execution
            try{
                noKillSwitchForceCheck(() -> sutController.invokeScheduleTasks(command.tasks, responseDto, queryFromDatabase));
            } catch (Exception e) {
                String msg = "Thrown exception in executing schedule task: " + e.getMessage();
                SimpleLogger.error(msg, e);
                responseDto.error500Msg = msg;
                return Response.status(500).entity(WrappedResponseDto.withData(responseDto)).build();
            }
        }

        if (killSwitch)
            sutController.setKillSwitch(true);

        return Response.status(200).entity(WrappedResponseDto.withData(responseDto)).build();
    }


    @Path(ControllerConstants.DERIVE_PARAMS)
    @Consumes(MediaType.APPLICATION_JSON)
    @POST
    public Response deriveParams(List<DerivedParamChangeReqDto> dtos){

        List<DeriveParamResponseDto> results = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for(DerivedParamChangeReqDto dto : dtos){
            noKillSwitch(() -> {
                try {
                    String value = sutController.deriveObjectParameterData(dto.paramName, dto.jsonData, dto.entryPoint);
                    DeriveParamResponseDto response = new DeriveParamResponseDto();
                    response.paramName = dto.paramName;
                    response.paramValue = value;
                    response.actionIndex = dto.actionIndex;
                    results.add(response);
                } catch (Exception e) {
                    String msg = "ERROR: failed to derived object parameter for '"
                            + dto.paramName +"': " + e.getMessage();
                    SimpleLogger.error(msg, e);
                    errors.add(msg);
                }
            });
        }

        if(!errors.isEmpty()){
            String msg = "There were " + errors.size() + " errors.\n";
            msg += String.join("\n", errors);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }

        return Response.status(200).entity(WrappedResponseDto.withData(results)).build();
    }

    @Path(ControllerConstants.NEW_ACTION)
    @Consumes(MediaType.APPLICATION_JSON)
    @PUT
    public Response newAction(
            ActionDto dto,
            @QueryParam("queryFromDatabase")
            @DefaultValue("true")
            boolean queryFromDatabase,
            @Context HttpServletRequest httpServletRequest) {
        // notify that the action is executing
        noKillSwitch(() -> sutController.setExecutingAction(true));

        // executingInitSql should be false when reaching here
        assert (!ExecutionTracer.isExecutingInitSql());
        /*
            Note: as PUT is idempotent, it can be repeated...
            so need to handle such possibility here
         */
        Integer index = dto.index;
        Integer current = sutController.getActionIndex();
        if (index == current) {
            SimpleLogger.warn("Repeated PUT on newAction for same index " + index);
        } else {

            assert trackRequestSource(httpServletRequest);

            //this MUST not be inside a noKillSwitch, as it sets to false
            sutController.newAction(dto, queryFromDatabase);

            if (dto.rpcCall != null) {
                ActionResponseDto authResponseDto = null;
                if (dto.rpcCall.authSetup != null) {
                    // execute auth setup
                    authResponseDto = new ActionResponseDto();
                    try {
                        if (LocalAuthSetupSchema.isLocalAuthSetup(dto.rpcCall.authSetup)) {
                            sutController.executeHandleLocalAuthenticationSetup(dto.rpcCall.authSetup, authResponseDto);
                        } else
                            sutController.executeAction(dto.rpcCall.authSetup, authResponseDto);
                    } catch (Exception e) {
                        String msg = "Fail to execute auth setup and thrown exception: " + e.getMessage();
                        SimpleLogger.error(msg, e);
                    }
                }

                ActionResponseDto responseDto = new ActionResponseDto();
                responseDto.index = index;
                try {
                    sutController.executeAction(dto.rpcCall, responseDto);
                    if (authResponseDto != null && authResponseDto.testScript != null && !authResponseDto.testScript.isEmpty()) {
                        responseDto.testScript.addAll(0, authResponseDto.testScript);
                    }
                    return Response.status(200).entity(WrappedResponseDto.withData(responseDto)).build();
                } catch (Exception e) {
                    // TODO handle exception on responseDto later
                    String msg = "Thrown exception: " + e.getMessage();
                    SimpleLogger.error(msg, e);
                    responseDto.error500Msg = msg;
                    return Response.status(500).entity(WrappedResponseDto.withData(responseDto)).build();
                }

            }

            if (dto.asyncApiCall != null) {

                AsyncApiReplyDto replyDto = new AsyncApiReplyDto();
                replyDto.index = index;
                boolean wasDriver = ExecutionTracer.isExecutingDriverAction();

                try {
                    /*
                        So that the driver's own broker client calls are not recorded as the SUT's,
                        when the driver's classes are instrumented. Only this thread: the SUT's
                        threads keep consuming meanwhile.
                     */
                    ExecutionTracer.setExecutingDriverAction(true);
                    sutController.executeAsyncApiAction(dto.asyncApiCall, replyDto);
                } catch (Exception e) {
                    /*
                        Failing to publish is not a finding about the service, it is a broken
                        setup, so it is reported as such rather than as silence in answer to a
                        promised reply.
                     */
                    String msg = "Thrown exception when publishing a message: " + e.getMessage();
                    SimpleLogger.error(msg, e);
                    replyDto.published = false;
                    replyDto.errorMessage = msg;
                    return Response.status(500).entity(WrappedResponseDto.withData(replyDto)).build();
                } finally {
                    ExecutionTracer.setExecutingDriverAction(wasDriver);
                }

                if (!Boolean.TRUE.equals(replyDto.published)) {
                    /*
                        The driver says the message was not published, or does not say: nothing
                        to wait for. The core stops the test here, as after a failure.
                     */
                    return Response.status(200).entity(WrappedResponseDto.withData(replyDto)).build();
                }

                /*
                    The driver is done, but the service may not be: it handles the message on a
                    thread of its own. The action stays open while it does, so that what it
                    covers is still credited to this action rather than to the next one, or
                    lost once the results are collected. Not inside a noKillSwitch: the switch
                    was already turned off for this action by newAction above, and must stay
                    off for the service's threads, not only this one.
                 */
                asyncApiSettle.settle(dto.asyncApiCall, replyDto,
                        sutController::getObjectiveUpdateCount, sutController::getMessageHandlingState);

                return Response.status(200).entity(WrappedResponseDto.withData(replyDto)).build();
            }
        }

        return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
    }


    @Path(ControllerConstants.DATABASE_COMMAND)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeDatabaseCommand(DatabaseCommandDto dto, @Context HttpServletRequest httpServletRequest) {

        Integer id = dto.idCounter;
        if (id != null) {
            if (lastSqlCommandId != null && id <= lastSqlCommandId) {
                SimpleLogger.warn("SQL command with id " + id + " has not arrived in order. Last received id : " + lastSqlCommandId);

                /*
                    if it had insertions, we silently skip doing it twice.
                    but a problem here is that we would lose any info on the auto-generated keys :(
                 */
                if (dto.insertions != null && !dto.insertions.isEmpty()) {
                    return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
                }
            }
            lastSqlCommandId = id;
        }

        assert trackRequestSource(httpServletRequest);

        try {

            /*
                ignore to collect sql created by evomaster for initialization
                note that
                    even if SqlScriptRunner.execCommand is not instrumented,
                    it can refer to a proxy, and the proxy itself is likely
                    going to be instrumented (as not in org.evomaster)
             */
            sutController.setExecutingInitSql(true);

            // collect info about tables to insert
            noKillSwitch(() -> sutController.addTableToInserted(dto.insertions.stream().map(x -> x.targetTable).collect(Collectors.toList())));

            SimpleLogger.debug("Received database command");

            Connection connection = noKillSwitch(() -> sutController.getConnectionIfExist());
            if (connection == null) {
                String msg = "No active database connection";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.command == null && (dto.insertions == null || dto.insertions.isEmpty())) {
                String msg = "No input command";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.command != null && dto.insertions != null && !dto.insertions.isEmpty()) {
                String msg = "Only 1 command can be specified";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.insertions != null) {
                if (dto.insertions.stream().anyMatch(i -> i.targetTable == null || i.targetTable.isEmpty())) {
                    String msg = "Insertion with no target table";
                    SimpleLogger.warn(msg);
                    return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
                }
            }

            QueryResult queryResult = null;
            final InsertionResultsDto insertionResultsDto;


            try {
                if (dto.command != null) {
                    insertionResultsDto = null;
                    queryResult = SqlScriptRunner.execCommand(connection, dto.command);
                } else {
                    insertionResultsDto = SqlScriptRunner.execInsert(connection, dto.insertions);
                    noKillSwitch(() -> {
                        for (int i = 0; i < insertionResultsDto.executionResults.size(); i++) {
                            if (insertionResultsDto.executionResults.get(i))
                                sutController.addSuccessfulInitSqlInsertion(dto.insertions.get(i));
                        }
                    });
                }
            } catch (Exception e) {
                String msg = "Failed to execute database command: " + e.getMessage();
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (queryResult != null) {
                return Response.status(200).entity(WrappedResponseDto.withData(queryResult.toDto())).build();
            } else if (insertionResultsDto != null) {
                return Response.status(200).entity(WrappedResponseDto.withData(insertionResultsDto)).build();
            } else {
                return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
            }

        } catch (RuntimeException e) {
            /*
                FIXME: ideally, would not need to do a try/catch on each single endpoint,
                as could configure Jetty/Jackson to log all errors.
                But even after spending hours googling it, haven't managed to configure it
             */

            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitSql(false);
        }
    }

    @Path(ControllerConstants.MONGO_INSERTION)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeMongoInsertion(MongoDatabaseCommandDto dto, @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {

            sutController.setExecutingInitMongo(true);

            SimpleLogger.debug("Received mongo database command");

            Object connection = noKillSwitch(sutController::getMongoConnection);
            if (connection == null) {
                String msg = "No active database connection";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.insertions == null || dto.insertions.isEmpty()) {
                String msg = "No input command";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.insertions.stream().anyMatch(i -> i.collectionName.isEmpty() || i.databaseName.isEmpty())) {
                String msg = "Insertion with no target collection or database";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            MongoInsertionResultsDto mongoInsertionResultsDto = null;


            try {
                mongoInsertionResultsDto = MongoScriptRunner.executeInsert(connection, dto.insertions);
            } catch (Exception e) {
                String msg = "Failed to execute database command: " + e.getMessage();
                SimpleLogger.warn(msg);
                mongoInsertionResultsDto = new MongoInsertionResultsDto();
                mongoInsertionResultsDto.handleFailedInsertion(dto.insertions, e);
                return Response.status(400).entity(WrappedResponseDto.withData(mongoInsertionResultsDto)).build();
            }

            if (mongoInsertionResultsDto != null) {
                return Response.status(200).entity(WrappedResponseDto.withData(mongoInsertionResultsDto)).build();
            } else {
                return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
            }

        } catch (RuntimeException e) {
            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitMongo(false);
        }
    }

    @Path(ControllerConstants.REDIS_INSERTION)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeRedisInsertion(
            RedisDatabaseCommandsDto dto,
            @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {
            sutController.setExecutingInitRedis(true);

            ReflectionBasedRedisClient connection =
                    noKillSwitch(sutController::getRedisConnection);

            if (connection == null) {
                String msg = "No active Redis connection";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto.insertions == null || dto.insertions.isEmpty()) {
                String msg = "No input command";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            RedisInsertionResultsDto redisResultsDto;
            try {
                redisResultsDto = RedisCommandExecutor.executeInsert(
                        connection, dto.insertions);
            } catch (Exception e) {
                String msg = "Failed to execute Redis command: " + e.getMessage();
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            if (!redisResultsDto.executionResults.isEmpty()) {
                return Response.status(200)
                        .entity(WrappedResponseDto.withData(redisResultsDto)).build();
            } else {
                return Response.status(204).entity(WrappedResponseDto.withNoData()).build();
            }


        } catch (RuntimeException e) {
            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500)
                    .entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitRedis(false);
        }
    }

    /**
     * Executes DynamoDB initialization insertions.
     *
     * @param dto insertion commands
     * @param httpServletRequest request metadata
     * @return insertion results
     */
    @Path(ControllerConstants.DYNAMODB_INSERTION)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeDynamoDbInsertion(
            DynamoDbDatabaseCommandsDto dto,
            @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);
        try {
            sutController.setExecutingInitDynamoDb(true);
            Object connection = noKillSwitch(sutController::getDynamoDbConnection);
            if (connection == null) {
                return Response.status(400)
                        .entity(WrappedResponseDto.withError("No active DynamoDB connection")).build();
            }
            if (dto == null || dto.insertions == null || dto.insertions.isEmpty()) {
                return Response.status(400)
                        .entity(WrappedResponseDto.withError("No input command")).build();
            }
            if (dto.insertions.stream().anyMatch(i -> i == null || i.tableName == null
                    || i.tableName.isEmpty() || i.attributes == null || i.attributes.isEmpty())) {
                return Response.status(400)
                        .entity(WrappedResponseDto.withError("Insertion with no table or attributes")).build();
            }
            DynamoDbInsertionResultsDto results = new ReflectionBasedDynamoDbClient(connection)
                    .executeInsertions(dto.insertions);
            return Response.status(200).entity(WrappedResponseDto.withData(results)).build();
        } catch (RuntimeException e) {
            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitDynamoDb(false);
        }
    }

    /**
     * Executes Cassandra initialisation insertions.
     *
     * @param dto insertion commands
     * @param httpServletRequest request metadata
     * @return insertion results, stating for each insertion whether it executed successfully
     */
    @Path(ControllerConstants.CASSANDRA_INSERTION)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeCassandraInsertion(
            CassandraDatabaseCommandDto dto,
            @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {
             sutController.setExecutingInitCassandra(true);

            Object connection = noKillSwitch(sutController::getCassandraConnection);

            if (connection == null) {
                String msg = "No active Cassandra connection";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            if (dto == null || dto.insertions == null || dto.insertions.isEmpty()) {
                String msg = "No input command";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            CassandraInsertionResultsDto results;
            try {
                results = CassandraScriptRunner.executeInsert(connection, dto.insertions);
            } catch (Exception e) {
                String msg = "Failed to execute Cassandra insertions: " + e.getMessage();
                SimpleLogger.warn(msg, e);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            /*
                A failed insertion is reported as such in the results, and does not invalidate the
                insertions that follow it, as Cassandra has no references between rows. As such, and
                like for SQL, a partially failed batch is still a 200, with one result per insertion.
             */
            return Response.status(200).entity(WrappedResponseDto.withData(results)).build();

        } catch (RuntimeException e) {
            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500)
                    .entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitCassandra(false);
        }
    }

    @Path(ControllerConstants.NEO4J_INSERTION)
    @Consumes(Formats.JSON_V1)
    @POST
    public Response executeNeo4jInsertion(
            Neo4jDatabaseCommandsDto dto,
            @Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {
            sutController.setExecutingInitNeo4j(true);

            ReflectionBasedNeo4jClient connection =
                    noKillSwitch(sutController::getNeo4jConnection);

            if (connection == null) {
                String msg = "No active Neo4j connection";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            boolean noNodes = dto.nodes == null || dto.nodes.isEmpty();
            boolean noEdges = dto.edges == null || dto.edges.isEmpty();
            if (noNodes && noEdges) {
                String msg = "No input command";
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            Neo4jInsertionResultsDto neo4jResultsDto;
            try {
                neo4jResultsDto = Neo4jScriptRunner.executeInsert(connection, dto);
            } catch (Exception e) {
                String msg = "Failed to execute Neo4j insertion: " + e.getMessage();
                SimpleLogger.warn(msg);
                return Response.status(400)
                        .entity(WrappedResponseDto.withError(msg)).build();
            }

            return Response.status(200)
                    .entity(WrappedResponseDto.withData(neo4jResultsDto)).build();

        } catch (RuntimeException e) {
            String msg = "Thrown exception: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500)
                    .entity(WrappedResponseDto.withError(msg)).build();
        } finally {
            sutController.setExecutingInitNeo4j(false);
        }
    }

    @Path(ControllerConstants.NEO4J_EXISTING_DATA)
    @GET
    public Response getNeo4jExistingData(@Context HttpServletRequest httpServletRequest) {

        assert trackRequestSource(httpServletRequest);

        try {
            ReflectionBasedNeo4jClient connection = noKillSwitch(sutController::getNeo4jConnection);
            if (connection == null) {
                String msg = "No active Neo4j connection";
                SimpleLogger.warn(msg);
                return Response.status(400).entity(WrappedResponseDto.withError(msg)).build();
            }

            UnitsInfoDto unitsInfo = noKillSwitch(() -> sutController.getUnitsInfoDto());
            List<Neo4jEntityDto> entities = unitsInfo == null ? null : unitsInfo.neo4jEntities;
            Neo4jGraph graph = noKillSwitch(sutController::getNeo4jGraphSnapshot);
            Neo4jExistingDataDto existingData = noKillSwitch(() -> new Neo4jUniqueKeyReader().read(connection, graph, entities));
            return Response.status(200).entity(WrappedResponseDto.withData(existingData)).build();

        } catch (RuntimeException e) {
            String msg = "Failed to read the existing Neo4j data: " + e.getMessage();
            SimpleLogger.error(msg, e);
            return Response.status(500).entity(WrappedResponseDto.withError(msg)).build();
        }
    }
}
