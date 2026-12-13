package org.evomaster.core.problem.rest.service.sampler

import com.google.inject.Inject
import org.evomaster.client.java.controller.api.dto.SutInfoDto
import org.evomaster.client.java.controller.api.dto.problem.ExternalServiceDto
import org.evomaster.client.java.instrumentation.shared.TaintInputName
import org.evomaster.core.AnsiColor
import org.evomaster.core.EMConfig
import org.evomaster.core.StartService
import org.evomaster.core.config.ConfigProblemException
import org.evomaster.core.llm.FieldInfo
import org.evomaster.core.llm.service.DictionaryService
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.externalservice.ExternalService
import org.evomaster.core.problem.externalservice.HostnameResolutionInfo
import org.evomaster.core.problem.externalservice.httpws.HttpExternalServiceInfo
import org.evomaster.core.problem.externalservice.httpws.service.HttpWsExternalServiceHandler
import org.evomaster.core.problem.httpws.HttpWsAction
import org.evomaster.core.problem.httpws.service.HttpWsSampler
import org.evomaster.core.problem.rest.*
import org.evomaster.core.problem.rest.builder.RestActionBuilderV3
import org.evomaster.core.problem.rest.builder.RestActionBuilderV3.buildActionBasedOnUrl
import org.evomaster.core.problem.rest.builder.RestGeneSpecialNames
import org.evomaster.core.problem.rest.data.Endpoint
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.param.HeaderParam
import org.evomaster.core.problem.rest.param.QueryParam
import org.evomaster.core.problem.rest.schema.OpenApiAccess
import org.evomaster.core.problem.rest.schema.RestSchema
import org.evomaster.core.problem.rest.schema.SchemaLocation
import org.evomaster.core.problem.rest.schema.SchemaOpenAPI
import org.evomaster.core.problem.rest.schema.SchemaUtils
import org.evomaster.core.problem.rest.seeding.Parser
import org.evomaster.core.problem.rest.seeding.postman.PostmanParser
import org.evomaster.core.problem.rest.service.AIResponseClassifier
import org.evomaster.core.problem.rest.service.ArazzoWorkflowsService
import org.evomaster.core.problem.rest.service.BodyContentTypeService
import org.evomaster.core.problem.rest.service.RestIndividualBuilder
import org.evomaster.core.remote.SutProblemException
import org.evomaster.core.remote.service.RemoteController
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.wrapper.CustomMutationRateGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.service.DataPool
import org.evomaster.core.search.tracer.Traceable
import org.evomaster.core.search.warning.GeneralWarning
import org.evomaster.core.search.warning.WarningCategory
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import javax.annotation.PostConstruct
import kotlin.sequences.forEach



abstract class AbstractRestSampler : HttpWsSampler<RestIndividual>() {

    companion object {
        private val log: Logger = LoggerFactory.getLogger(AbstractRestSampler::class.java)

        const val CALL_TO_SWAGGER_ID =  "Call to Swagger"
    }

    @Inject
    protected lateinit var configuration: EMConfig

    @Inject
    protected lateinit var builder: RestIndividualBuilder

    @Inject
    protected lateinit var responseClassifier: AIResponseClassifier

    @Inject
    protected lateinit var dictionaryService: DictionaryService

    // TODO: This will moved under ApiWsSampler once RPC and GraphQL support is completed
    @Inject
    protected lateinit var externalServiceHandler: HttpWsExternalServiceHandler

    @Inject
    protected lateinit var dataPool: DataPool

    @Inject
    protected lateinit var arazzoWorkflowsService: ArazzoWorkflowsService

    @Inject
    protected lateinit var bodyContentTypeService: BodyContentTypeService

    protected val adHocInitialIndividuals: MutableList<RestIndividual> = mutableListOf()

    lateinit var schemaHolder: RestSchema
        protected set

    private lateinit var infoDto: SutInfoDto

    lateinit var skippedEndpoints : List<Endpoint>
        private set


//    @PostConstruct
    @StartService([])
    open fun initialize() {

        log.debug("Initializing {}", AbstractRestSampler::class.simpleName)

        if(configuration.blackBox){
            initForBlackBox()
            return
        }

        rc.checkConnection()

        val started = rc.startSUT()
        if (!started) {
            throw SutProblemException("Failed to start the system under test")
        }

        infoDto = rc.getSutInfo()
                ?: throw SutProblemException("Failed to retrieve the info about the system under test")

        val problem = infoDto.restProblem
                ?: throw SutProblemException("Missing problem definition object")

        val openApiURL = problem.openApiUrl
        val openApiSchema = problem.openApiSchema

        // set up authentications moved up since we are going to get authentication info from HttpWsSampler
        setupAuthenticationForWhiteBox(infoDto)

        val swagger = if(!config.overrideOpenAPIUrl.isNullOrBlank()){
            OpenApiAccess.getOpenAPIFromLocation(config.overrideOpenAPIUrl,authentications)
        }else if(!openApiURL.isNullOrBlank()) {
            OpenApiAccess.getOpenAPIFromLocation(openApiURL,authentications)
        } else if(! openApiSchema.isNullOrBlank()){
            OpenApiAccess.parseOpenApi(openApiSchema, SchemaLocation.MEMORY)
        } else {
            throw SutProblemException("No info on the OpenAPI schema was provided")
        }
        val transformed = applyOverlays(swagger)

        schemaHolder = RestSchema(transformed)
        schemaHolder.validate()

        // The code should never reach this line without a valid swagger.
        actionCluster.clear()
        skippedEndpoints = EndpointFilter.getEndpointsToSkip(config, schemaHolder, infoDto)
        val messages = RestActionBuilderV3.addActionsFromSwagger(schemaHolder, actionCluster, skippedEndpoints, RestActionBuilderV3.Options(config))
        handleMessages(messages)

        if(config.extraQueryParam){
            addExtraQueryParam(actionCluster)
        }
        if(config.extraHeader){
            addExtraHeader(actionCluster)
        }

        if(problem.derivedParams != null) {
            initializeDerivedParamRules(problem.derivedParams)
        }

        updateDataPoolBasedOnSchema(actionCluster)

        if (isArazzoActive()) {
            arazzoWorkflowsService.load(schemaHolder.main.schemaParsed, config.arazzoLocation)
        }

        initSqlInfo(infoDto)
        initNeo4jInfo(infoDto)

        initHostnameInfo(infoDto)

        initExternalServiceInfo(infoDto)

        // TODO: temp
        if (problem.servicesToNotMock != null) {
            registerExternalServicesToSkip(problem.servicesToNotMock)
        }

        initAdHocInitialIndividuals()

        if (config.seedTestCases)
            initSeededTests()

        postInits()

        updateConfigBasedOnSutInfoDto(infoDto)

        log.debug("Done initializing {}", AbstractRestSampler::class.simpleName)
    }

    /**
     * It is decided whether to use the sampleAtRandom with Arazzo or not.
     */
    override fun sampleAtRandom(): RestIndividual {
        return if (shouldUseArazzoSampling()) {
            arazzoWorkflowsService.sampleAtRandom()
        } else {
            sampleAtRandomFromOpenApiSchema()
        }
    }

    /**
     * Random sampling based on the OpenAPI-derived action cluster.
     * This is the fallback used by [sampleAtRandom] when Arazzo is not active.
     */
    protected abstract fun sampleAtRandomFromOpenApiSchema(): RestIndividual

    override fun samplePostProcessing(ind: RestIndividual) {
        super.samplePostProcessing(ind)
        ind.seeMainExecutableActions().forEach { bodyContentTypeService.repair(it) }
    }

    override fun sampleRandomAction(noAuthP: Double): HttpWsAction {

        val action = super.sampleRandomAction(noAuthP)

        if(config.isEnabledAIModelForResponseClassification()) {
            responseClassifier.attemptRepair(action as RestCallAction)
        }

        return action
    }


    private fun addExtraQueryParam(actionCluster: Map<String, Action>){

        val key = TaintInputName.EXTRA_PARAM_TAINT

        actionCluster.values.forEach {
            (it as RestCallAction).addParam(QueryParam(key,
                CustomMutationRateGene(key,
                    OptionalGene(
                        key,
                        CustomMutationRateGene(key, StringGene(key, "42"), 0.0),
                        searchPercentageActive = config.searchPercentageExtraHandling
                    ),
                    probability = 1.0,
                    searchPercentageActive = config.searchPercentageExtraHandling
                )
            ))
        }
    }

    private fun addExtraHeader(actionCluster: Map<String, Action>){

        val key = TaintInputName.EXTRA_HEADER_TAINT

        actionCluster.values.forEach {
            (it as RestCallAction).addParam(HeaderParam(key,
                CustomMutationRateGene(key,
                    OptionalGene(
                        key,
                        CustomMutationRateGene(key, StringGene(key, "42"), 0.0),
                        searchPercentageActive = config.searchPercentageExtraHandling
                    ),
                    probability = 1.0,
                    searchPercentageActive = config.searchPercentageExtraHandling
                )
            ))
        }
    }


    /**
     * create AdHocInitialIndividuals
     */
    fun initAdHocInitialIndividuals(){
        customizeAdHocInitialIndividuals()
    }

    override fun initSeededTests(infoDto: SutInfoDto?) {
        // if test case seeding is enabled, add those test cases too
        if (!config.seedTestCases) {
            throw IllegalStateException("'seedTestCases' should be true when initializing seeded tests")
        }
        val parser = getParser()
        val seededTestCases = parser.parseTestCases(config.seedTestCasesPath)
        seededIndividuals.addAll(seededTestCases.map {
            it.forEach { a -> a.doInitialize() }
            createIndividual(SampleType.SEEDED, it)
        })
    }


    override fun getPreDefinedIndividuals() : List<RestIndividual>{
        val addCallAction = addCallToSwagger() ?: return listOf()
        addCallAction.doInitialize()
        return listOf(createIndividual(SampleType.PREDEFINED,mutableListOf(addCallAction)))
    }

    open fun getExcludedActions() : List<RestCallAction>{
        val addCallAction = addCallToSwagger() ?: return listOf()
        return listOf(addCallAction)
    }

    /*
        This is mainly done for the coverage of the generated tests, in case there are targets
        on the endpoint from which the schema is fetched from.
        particularly important for NodeJS applications
     */
    private fun addCallToSwagger() : RestCallAction?{

        if (configuration.blackBox) {
            return if (configuration.bbSwaggerUrl.startsWith("http", true)){
                buildActionBasedOnUrl(BlackBoxUtils.targetUrl(config,this), CALL_TO_SWAGGER_ID, HttpVerb.GET, configuration.bbSwaggerUrl, true)
            } else
                null
        }

        val base = infoDto.baseUrlOfSUT
        val openapi = infoDto.restProblem.openApiUrl

        if(openapi == null || !openapi.startsWith(base)){
            /*
                We only make the call if schema is on same host:port of the API,
                ie coming from SUT. Otherwise would not be much of the point.
             */
            return null
        }

        return buildActionBasedOnUrl(base, CALL_TO_SWAGGER_ID, HttpVerb.GET, openapi, true)
    }

    /**
     * customize AdHocInitialIndividuals
     */
    abstract fun customizeAdHocInitialIndividuals()

    /**
     * post action after InitialIndividuals are crated
     */
    open fun postInits(){
        //do nothing
    }

    override fun resetSpecialInit() {
        initAdHocInitialIndividuals()
    }


    private fun retrieveOverlays() : List<String>? {
        val overlays = SchemaUtils.readOverlayFiles(config.overlay, config.overlayFileSuffixes)

        if(overlays!=null && overlays.isEmpty()){
            throw ConfigProblemException("Could not find any Overlay file in '${config.overlay}' given the suffixes '${config.overlayFileSuffixes}'")
        }

        return overlays
    }

    private fun applyOverlays(openApi: SchemaOpenAPI) : SchemaOpenAPI{

        val overlays = retrieveOverlays()

        val transformed = try{
            openApi.withOverlays(overlays, config.overlayLenient)
        }catch (e: Exception){
            throw ConfigProblemException(e.message ?: "Failed to apply overlays")
        }
        return transformed
    }

    private fun initForBlackBox() {

        setupAuthenticationForBlackBox()

        // retrieve the swagger
        val swagger = OpenApiAccess.getOpenAPIFromLocation(configuration.bbSwaggerUrl, authentications)
        val transformed = applyOverlays(swagger)

        schemaHolder = RestSchema(transformed)
        schemaHolder.validate()

        actionCluster.clear()
        // Add all paths to list of paths to ignore except endpointFocus
        skippedEndpoints = EndpointFilter.getEndpointsToSkip(config,schemaHolder)
        val messages = RestActionBuilderV3.addActionsFromSwagger(schemaHolder, actionCluster, skippedEndpoints, RestActionBuilderV3.Options(config))
        handleMessages(messages)

        initAdHocInitialIndividuals()
        if (config.seedTestCases) {
            initSeededTests()
        }

        updateDataPoolBasedOnSchema(actionCluster)


        log.debug("Done initializing {}", AbstractRestSampler::class.simpleName)
    }

    private fun handleMessages(messages: List<String>){
        if(messages.isEmpty()){
            return
        }

        LoggingUtil.getInfoLogger().warn(AnsiColor.inRed("There are ${messages.size} detected issues when analyzing the schema." +
                " These are not necessarily problems in the schema, but possible (temporary) limitations of EvoMaster" +
                " itself."))
        messages.forEachIndexed { index, s ->
            LoggingUtil.getInfoLogger().warn(AnsiColor.inYellow("$index: $s"))

            warningsAggregator.addWarning(GeneralWarning(WarningCategory.SCHEMA,s))
        }
    }

    override fun hasSpecialInitForSmartSampler(): Boolean {
        return (adHocInitialIndividuals.isNotEmpty() && config.isEnabledSmartSampling())
    }

    /**
     * @return size of adHocInitialIndividuals
     */
    fun getSizeOfAdHocInitialIndividuals() = adHocInitialIndividuals.size

    /**
     * @return a list of adHocInitialIndividuals which have not been executed yet
     *
     * it is only used for debugging
     */
    fun getNotExecutedAdHocInitialIndividuals() = adHocInitialIndividuals.toList()

    /**
     * @return a created individual with specified actions, i.e., [restCalls].
     * All actions must have been already initialized
     */
    open fun createIndividual(sampleType: SampleType, restCalls: MutableList<RestCallAction>): RestIndividual {
        if(restCalls.any { !it.isInitialized() }){
            throw IllegalArgumentException("Action is not initialized")
        }
        val ind =  RestIndividual(restCalls, sampleType, mutableListOf()//, usedObjects.copy()
                ,trackOperator = if (config.trackingEnabled()) this else null, index = if (config.trackingEnabled()) time.evaluatedIndividuals else Traceable.DEFAULT_INDEX)
        ind.doInitializeLocalId()
//        ind.computeTransitiveBindingGenes()
        ind.doGlobalInitialize(searchGlobalState)
        org.evomaster.core.Lazy.assert { ind.isInitialized() }
        return ind
    }

    private fun getParser(): Parser {
        return when(config.seedTestCasesFormat) {
            EMConfig.SeedTestCasesFormat.POSTMAN ->
                PostmanParser(seeAvailableActions().filterIsInstance<RestCallAction>(), schemaHolder.main.schemaParsed)
        }
    }

    /**
     * To collect external service info through SutInfoDto
     */
    private fun initHostnameInfo(info: SutInfoDto) {
        if (info.bootTimeInfoDto?.hostnameResolutionInfoDtos != null) {
            info.bootTimeInfoDto.hostnameResolutionInfoDtos.forEach {
                externalServiceHandler.addHostname(HostnameResolutionInfo(
                    it.remoteHostname,
                    it.resolvedAddress
                ))
            }
        }
    }

    /**
     * To collect external service info through SutInfoDto
     */
    private fun initExternalServiceInfo(info: SutInfoDto) {
        if (info.bootTimeInfoDto?.externalServicesDto != null) {
            info.bootTimeInfoDto.externalServicesDto.forEach {
                externalServiceHandler.addExternalService(
                    HttpExternalServiceInfo(
                        it.protocol,
                        it.remoteHostname,
                        it.remotePort
                )
                )
            }
        }
    }

    private fun registerExternalServicesToSkip(services: List<ExternalServiceDto>) {
        services.forEach {
            externalServiceHandler.registerExternalServiceToSkip(
                ExternalService(
                it.hostname,
                it.port
            )
            )
        }
    }


    private fun updateDataPoolBasedOnSchema(actionCluster: MutableMap<String, Action>){

        //pre-filled dictionary and LLM
        if(dictionaryService.isActive()){
            updateDictionaryService(actionCluster)
        }

        //fields inside object examples
        if(config.useObjectExampleDataPool){
            feedObjectExamplesToDataPool(actionCluster)
        }
    }

    private fun updateDictionaryService(actionCluster: MutableMap<String, Action>) {
        actionCluster.values
            .flatMap { it.seeAllGenes() }
            .filterIsInstance<StringGene>()
            .filter{g -> RestGeneSpecialNames.entries.none { e -> e.name == g.name } }
            .map { FieldInfo(it.name, it.description) }
            .let {
                if(it.isNotEmpty()) {
                    dictionaryService.updatePoolFromDictionary(it.toList())
                }
            }
    }

    private fun feedObjectExamplesToDataPool(actionCluster: Map<String, Action>) {

        actionCluster.values.asSequence()
            .flatMap { it.seeAllGenes() }
            .filterIsInstance<EnumGene<String>>()
            //Not the cleanest option, but adding a further tag on Gene would likely had been worse.
            //This is based on what done in RestActionBuilderV3
            .filter{!it.treatAsNotString && it.valueNames==null && it.values.size == 1}
            .filter{g -> RestGeneSpecialNames.entries.none { e -> e.name == g.name } }
            .forEach {
                dataPool.addValueFromExamples(it.name, it.getValueAsRawString())
            }
    }

    private fun isArazzoActive(): Boolean =
        config.isEnabledArazzoSampling() && config.arazzoLocation.isNotBlank()

    private fun shouldUseArazzoSampling(): Boolean {
        if (!isArazzoActive()) {
            return false
        }
        return randomness.nextBoolean(config.probOfArazzoSampling)
    }

}
