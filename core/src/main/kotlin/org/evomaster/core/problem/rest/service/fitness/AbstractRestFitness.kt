package org.evomaster.core.problem.rest.service.fitness

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonMappingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeType
import com.webfuzzing.commons.faults.DefinedFaultCategory
import org.evomaster.test.utils.EMTestUtils
import org.evomaster.client.java.controller.api.dto.ActionDto
import org.evomaster.client.java.controller.api.dto.AdditionalInfoDto
import org.evomaster.client.java.controller.api.dto.TestResultsDto
import org.evomaster.client.java.instrumentation.shared.ExternalServiceSharedUtils
import org.evomaster.core.Lazy
import org.evomaster.core.StartService
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.problem.enterprise.DetectedFault
import org.evomaster.core.problem.enterprise.ExperimentalFaultCategory
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.externalservice.HostnameResolutionAction
import org.evomaster.core.problem.externalservice.HostnameResolutionInfo
import org.evomaster.core.problem.externalservice.httpws.service.HarvestActualHttpWsResponseHandler
import org.evomaster.core.problem.externalservice.httpws.service.HttpWsExternalServiceHandler
import org.evomaster.core.problem.externalservice.httpws.HttpExternalServiceInfo
import org.evomaster.core.problem.httpws.auth.AuthUtils
import org.evomaster.core.problem.httpws.service.HttpWsFitness
import org.evomaster.core.problem.rest.*
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestCallResult
import org.evomaster.core.problem.rest.data.RestIndividual
import org.evomaster.core.problem.rest.link.RestLinkValueUpdater
import org.evomaster.core.problem.rest.oracle.HttpSemanticsOracle
import org.evomaster.core.problem.rest.oracle.HttpStatusOracle
import org.evomaster.core.problem.rest.oracle.RestSchemaOracle
import org.evomaster.core.problem.rest.oracle.RestSecurityOracle
import org.evomaster.core.problem.rest.param.BodyParam
import org.evomaster.core.problem.rest.param.HeaderParam
import org.evomaster.core.problem.rest.param.QueryParam
import org.evomaster.core.problem.rest.param.UpdateForBodyParam
import org.evomaster.core.problem.rest.service.AIResponseClassifier
import org.evomaster.core.problem.rest.service.BodyContentTypeService
import org.evomaster.core.problem.rest.service.CallGraphService
import org.evomaster.core.problem.rest.service.sampler.AbstractRestSampler
import org.evomaster.core.problem.rest.service.sampler.AbstractRestSampler.Companion.CALL_TO_SWAGGER_ID
import org.evomaster.core.problem.rest.service.RestIndividualBuilder
import org.evomaster.core.problem.security.service.SSRFAnalyser
import org.evomaster.core.problem.util.ParserDtoUtil
import org.evomaster.core.remote.HttpClientFactory
import org.evomaster.core.remote.SutProblemException
import org.evomaster.core.remote.TcpUtils
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.action.ActionResult
import org.evomaster.core.search.FitnessValue
import org.evomaster.core.search.GroupsOfChildren
import org.evomaster.core.search.action.ActionFilter
import org.evomaster.core.search.gene.*
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.interfaces.UserExamplesGene
import org.evomaster.core.search.gene.numeric.NumberGene
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.service.DataPool
import org.evomaster.core.search.service.ExecutionStats
import org.evomaster.core.search.service.Sampler
import org.evomaster.core.search.service.WarningsAggregator
import org.evomaster.core.search.warning.GeneralWarning
import org.evomaster.core.search.warning.WarningCategory
import org.evomaster.core.taint.TaintAnalysis
import org.evomaster.core.utils.TimeUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import com.google.inject.Inject
import org.evomaster.core.utils.JsonSupport
import javax.ws.rs.ProcessingException
import javax.ws.rs.client.Entity
import javax.ws.rs.client.Invocation
import javax.ws.rs.core.MediaType
import javax.ws.rs.core.NewCookie


abstract class AbstractRestFitness : HttpWsFitness<RestIndividual>() {

    // TODO: This will moved under ApiWsFitness once RPC and GraphQL support is completed
    @Inject
    protected lateinit var externalServiceHandler: HttpWsExternalServiceHandler

    @Inject
    protected lateinit var harvestResponseHandler: HarvestActualHttpWsResponseHandler

    @Inject
    protected lateinit var ssrfAnalyser: SSRFAnalyser

    @Inject
    protected lateinit var dataPool: DataPool

    @Inject
    protected lateinit var builder: RestIndividualBuilder

    @Inject
    protected lateinit var responseClassifier: AIResponseClassifier

    @Inject
    protected lateinit var callGraphService: CallGraphService

    @Inject
    protected lateinit var executionStats: ExecutionStats

    @Inject
    protected lateinit var securityOracle: RestSecurityOracle

    @Inject
    protected lateinit var warningsAggregator: WarningsAggregator

    @Inject
    protected lateinit var bodyContentTypeService: BodyContentTypeService

    //TODO refactor
    private lateinit var schemaOracle: RestSchemaOracle

    /**
     * All actions that can be defined from the OpenAPI schema
     */
    private lateinit var actionDefinitions: List<RestCallAction>


    @StartService([Sampler::class])
    fun initBean(){
        schemaOracle = RestSchemaOracle((sampler as AbstractRestSampler).schemaHolder)
        actionDefinitions = sampler.getActionDefinitions() as List<RestCallAction>
    }


    companion object {
        private val log: Logger = LoggerFactory.getLogger(AbstractRestFitness::class.java)

        //see org.springframework.http.HttpHeaders

        val knownHttpHeaders = setOf(
            "Accept",
            "Accept-Charset",
            "Accept-Encoding",
            "Accept-Language",
            "Accept-Patch",
            "Accept-Ranges",
            "Access-Control-Allow-Credentials",
            "Access-Control-Allow-Headers",
            "Access-Control-Allow-Methods",
            "Access-Control-Allow-Origin",
            "Access-Control-Expose-Headers",
            "Access-Control-Max-Age",
            "Access-Control-Request-Headers",
            "Access-Control-Request-Method",
            "Age",
            "Allow",
            "Authorization",
            "Cache-Control",
            "Connection",
            "Content-Encoding",
            "Content-Disposition",
            "Content-Language",
            "Content-Length",
            "Content-Location",
            "Content-Range",
            "Content-Type",
            "Cookie",
            "Date",
            "ETag",
            "Expect",
            "Expires",
            "From",
            "Host",
            "If-Match",
            "If-Modified-Since",
            "If-None-Match",
            "If-Range",
            "If-Unmodified-Since",
            "Last-Modified",
            "Link",
            "Location",
            "Max-Forwards",
            "Origin",
            "Pragma",
            "Proxy-Authenticate",
            "Proxy-Authorization",
            "Range",
            "Referer",
            "Retry-After",
            "Server",
            "Set-Cookie",
            "Set-Cookie2",
            "TE",
            "Trailer",
            "Transfer-Encoding",
            "Upgrade",
            "User-Agent",
            "Vary",
            "Via",
            "Warning",
            "WWW-Authenticate"
        ).map { it.lowercase() }.toSet()
    }


    /**
     * Based on what executed by the test, we might need to add new genes to the individual.
     * This for example can happen if we detected that the test is using headers or query
     * params that were not specified in the Swagger schema
     */
    open fun expandIndividual(
        individual: RestIndividual,
        additionalInfoList: List<AdditionalInfoDto>,
        actionResults: List<ActionResult>
    ) {

        if (individual.seeAllActions().size < additionalInfoList.size) {
            /*
                Note: as not all actions might had been executed, it might happen that
                there are less Info than declared actions.
                But the other way round should not really happen
             */
            log.warn("Length mismatch between ${individual.seeAllActions().size} actions and ${additionalInfoList.size} info data")
            return
        }

        /*
            actionResults contains only the REST calls that were executed on the client side,
            collected one by one during the test run. If execution was stopped early (e.g.,
            due to a stopping condition or timeout), fewer results are recorded here than
            the number of additional info entries the SUT reports back. This guard avoids
            an index-out-of-bounds when iterating below.
         */
        if (actionResults.size < additionalInfoList.size) {
            log.warn("Length mismatch between ${actionResults.size} action results and ${additionalInfoList.size} info data")
            return
        }

        for (i in additionalInfoList.indices) {

            val action = individual.seeAllActions()[i]
            val info = additionalInfoList[i]

            if (action !is RestCallAction) {
                continue
            }

            val result = actionResults[i] as RestCallResult

            /*
                Those are OptionalGenes, which MUST be off by default.
                We are changing the genotype, but MUST not change the phenotype.
                Otherwise, the fitness value we just computed would be wrong.

                TODO: should update default action templates in Sampler
             */

            info.headers
                .filter { name ->
                    !action.parameters.any { it is HeaderParam && it.name.equals(name, ignoreCase = true) }
                }
                .filter {
                    //ignore common HTTP headers which could mess up the requests
                    !knownHttpHeaders.contains(it.lowercase())
                }
                .forEach {
                    val gene = StringGene(it)
                    action.addParam(
                        HeaderParam(it,
                            OptionalGene(it, gene, false, requestSelection = true).apply { doInitialize() })
                    )
                }

            info.queryParameters
                .filter { name ->
                    //if parameter already exists, do not add it again
                    !action.parameters.any { it is QueryParam && it.name.equals(name, ignoreCase = true) }
                }
                .filter { name ->
                    /*
                        This one is very tricky. Some JEE-based frameworks could conflate URL query parameters and
                         parameters in body payload of form submissions in x-www-form-urlencoded format.
                         This happens for example in LanguageTool.
                     */
                    !action.parameters.any { b ->
                        b is BodyParam && b.isForm()
                                && b.seeGenes().flatMap { it.flatView() }
                            .any { it.name.equals(name, ignoreCase = true) }
                    }
                }
                .filter { name ->
                    /*
                        Another tricky case. Some frameworks like Spring can have hidden params to override the method
                        type of the requests. This is needed for handling web browsers without JS.
                        See https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/web/filter/HiddenHttpMethodFilter.html
                        This lead to meaningless tests with 405 responses.
                        So, we skip them.
                     */
                    name != "_method"
                }
                .forEach {
                    val gene = StringGene(it).apply { doInitialize(randomness) }
                    action.addParam(
                        QueryParam(it,
                            OptionalGene(it, gene, false, requestSelection = true).apply { doInitialize() })
                    )
                }

            if (result.getStatusCode() == 415) {
                /*
                    In theory, this should not happen.
                    415 means the media type of the sent payload is wrong.
                    There is no point for EvoMaster to do that, ie sending an XML to
                    an endpoint that expects a JSON.
                    Having such kind of test would be pretty pointless.

                    However, a POST/PUT could expect a payload and, if that is not specified
                    in OpenAPI, we could get a 415 when sending no data.
                 */
                if (action.parameters.none { it is BodyParam }) {

                    val obj = ObjectGene("body", listOf())
                    // TODO could look at "Accept" header instead of defaulting to JSON
                    val enumGene = EnumGene("contentType", listOf("application/json"))
                    val body = BodyParam(obj,enumGene)
                    body.seeGenes().forEach { it.doInitialize(randomness) }

                    val update = UpdateForBodyParam(body)

                    action.addParam(update)
                }
            }


            val dtoNames = info.parsedDtoNames

            val noBody = action.parameters.none { it is BodyParam }
            val emptyObject = !noBody &&
                    // this is the case of 415 handling
                    action.parameters.find { it is BodyParam }!!.let {
                        it.gene is ObjectGene && it.gene.fields.isEmpty()
                    }

            if (info.rawAccessOfHttpBodyPayload == true
                && dtoNames.isNotEmpty()
                && (noBody || emptyObject)
            ) {
                /*
                    The SUT tried to read the HTTP body payload, but there is no info
                    about it in the schema. This can happen when payloads are dynamically
                    loaded directly in the business logic of the SUT, and automated tools
                    like SpringDoc/SpringFox failed to infer what is read

                    TODO could handle other types besides JSON
                    TODO what to do if more than 1 DTO are registered?
                         Likely need a new MultiOptionGene similar to DisjunctionListRxGene
                 */
                if (dtoNames.size > 1) {
                    LoggingUtil.uniqueWarn(log, "More than 1 DTO option: [${dtoNames.sorted().joinToString(", ")}]")
                }
                val name = dtoNames.first()
                val obj = getGeneForDto(name)
                val enumGene = EnumGene("contentType", listOf("application/json"))
                val body = BodyParam(obj,enumGene)
                body.seeGenes().forEach { it.doInitialize(randomness) }
                val update = UpdateForBodyParam(body)
                action.addParam(update)
            }
        }
    }

    private fun getGeneForDto(name: String): Gene {

        if (!infoDto.unitsInfoDto.parsedDtos.containsKey(name)) {
            /*
                parsedDto info is update throughout the search.
                so, if info is missing, we re-fetch the whole data.
                Would be more efficient to just fetch new data, but,
                as this will happen seldom (at most N times for N dtos),
                no much point in optimizing it
             */
            infoDto = rc.getSutInfo()!!

            if (!infoDto.unitsInfoDto.parsedDtos.containsKey(name)) {
                throw RuntimeException("BUG: info for DTO $name is not available in the SUT driver")
            }
        }

        return ParserDtoUtil.getOrParseDtoWithSutInfo(infoDto, config.enableSchemaConstraintHandling)[name]!!
    }

    /**
     * Create local targets for each HTTP status code in each
     * API entry point
     */
    fun handleResponseTargets(
        fv: FitnessValue,
        actions: List<RestCallAction>,
        actionResults: List<ActionResult>,
        additionalInfoList: List<AdditionalInfoDto>
    ) {

        actionResults.indices
            .filter { actionResults[it] is RestCallResult }
            .forEach {
                val result = actionResults[it] as RestCallResult
                val status = result.getStatusCode() ?: -1
                val name = actions[it].getName()

                //objective for HTTP specific status code
                val statusId = idMapper.handleLocalTarget("$status:$name")
                fv.updateTarget(statusId, 1.0, it)

                handleAdvancedBlackBoxCriteria(fv, actions[it], result)
                handleHttpStatusOracles(fv, actions[it], result, it)

                val location5xx: String? = if (it < additionalInfoList.size)
                    getlocation5xx(status, additionalInfoList, it, result, name)
                else null
                handleAdditionalStatusTargetDescription(result, fv, status, name, it, location5xx)
                handleAuthTargets(status, actions, it, name, fv)
            }
    }

    private fun handleHttpStatusOracles(fv: FitnessValue, call: RestCallAction, result: RestCallResult, index: Int) {
        if(!config.statusOracles){
            return
        }
        if(!callGraphService.isInUse(call.verb, call.path)) {
            //avoid computing for call outside schema, as it can lead to false-positives
            return
        }

        val name = call.getName()

        HttpStatusOracle.checkOracles(call, result, (sampler as AbstractRestSampler).schemaHolder)
            .filter { config.isEnabledFaultCategory(it) }
            .forEach {
                val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(it, name))
                fv.updateTarget(scenarioId, 1.0, index)
                result.addFault(DetectedFault(it, name, null))
            }
    }

    private fun handleAuthTargets(
        status: Int,
        actions: List<RestCallAction>,
        actionIndex: Int,
        name: String,
        fv: FitnessValue
    ) {
        val action = actions[actionIndex]

        val unauthorized = !AuthUtils.checkUnauthorizedWithAuth(status, action)
        if (unauthorized) {
            /*
                        Note: at this point we cannot consider it as a bug, because it could be just a
                        misconfigured auth info.
                        however, if for other endpoints or parameters we get a 2xx, then it is clearly
                        a bug (although we need to make 100% sure of handling token caching accordingly).
                        but this would be check in specific security tests after the end of the search.
                     */
            val unauthorizedId = idMapper.handleLocalTarget("wrong_authorization:$name")
            fv.updateTarget(unauthorizedId, 1.0, actionIndex)
        }

        if(config.security && (sampler as AbstractRestSampler).authentications.isNotEmpty()){

            val label = when{
                StatusGroup.G_2xx.isInGroup(status) -> "2xx"
                status == 401  && !action.auth.requireMockHandling-> "401"
                status == 403 -> "403"
                else -> return
            }

            val targetId = idMapper.handleLocalTarget("Auth:${action.auth.name}:$name:$label")
            fv.updateTarget(targetId, 1.0, actionIndex)
        }
    }

    private fun handleAdvancedBlackBoxCriteria(fv: FitnessValue, call: RestCallAction, result: RestCallResult) {

        if(!config.advancedBlackBoxCoverage){
            return
        }
        val status = result.getStatusCode()
        val success = StatusGroup.G_2xx.isInGroup(status)

        //Links
        if(result.getAppliedLink()){
            //create objectives to keep track of followed links
            val root = "LINK_FOLLOWED"
            fv.coverTarget(idMapper.handleLocalTarget("${root}_${call.id}"))
            if(success) {
                fv.coverTarget(idMapper.handleLocalTarget("${root}_SUCCESS_${call.id}"))
            }
        }

        //Presence of query params
        call.parameters.filterIsInstance<QueryParam>().forEach {
            val gene = it.getGeneForQuery()
            val present = gene !is OptionalGene || gene.isActive
            val root = "QUERY_PARAM"
            val id = "${present}_${it.name}_${call.id}"

            //up to 4 targets
            fv.coverTarget(idMapper.handleLocalTarget("${root}_${id}"))
            if(success){
                fv.coverTarget(idMapper.handleLocalTarget("${root}_SUCCESS_${id}"))
            }
        }

        //Values in queries/paths
        //These will include examples/defaults
        call.parameters
            .forEach { p ->
                /*
                    This choice is arguable... otherwise might lead to big test suites with no benefit,
                    eg if just data saved on database with no impact on control flow...
                    TODO could be something to empirical investigate
                 */

                val root = "INPUT_${call.id}_${p.javaClass.simpleName}_${p.name}"

                val genes = if(p is BodyParam) {
                    listOf(p.contentTypeGene) // ie, ignore the payload
                } else {
                    p.seeGenes()
                }
                genes.flatMap { g -> g.flatView() }
                    .filter { g -> g.staticCheckIfImpactPhenotype() }
                    .forEach { g ->
                        if(g is EnumGene<*> || g is BooleanGene || g is NumberGene<*>) {
                            val prefix = "${root}_${g.name}"
                            val suffix = when (g) {
                                is EnumGene<*>, is BooleanGene -> g.getValueAsRawString()
                                is NumberGene<*> -> {
                                    val negative = g.getValueAsRawString().startsWith("-")
                                    if(negative) "negative" else "positive"
                                }
                                else -> throw IllegalStateException("Not handled type: ${g.javaClass}")
                            }
                            fv.coverTarget(idMapper.handleLocalTarget("${prefix}_${suffix}"))
                            if(success){
                                fv.coverTarget(idMapper.handleLocalTarget("${prefix}_SUCCESS_${suffix}"))
                            }
                        }
                    }
            }

        /*
            explicit targets for single example entries
         */
        val examples = call.seeAllGenes()
            .filter { it is UserExamplesGene && it.isUsedForExamples() }
            .filter { it.staticCheckIfImpactPhenotype() }

        examples.forEach {
            val name = (it.parent as Gene).name
            val label = when(it){
                is EnumGene<*> -> it.getValueAsRawString()
                is ChoiceGene<*> -> ""+it.activeGeneIndex
                else ->{
                    log.warn("Unhandled example gene type: ${it.javaClass}")
                    assert(false)
                    "undefined"
                }
            }

            val target = "EXAMPLE_${call.id}_${name}_$label"
            fv.coverTarget(idMapper.handleLocalTarget(target))
        }

        /*
            explicit targets for named examples, but only when fully used
         */
        val allExampleNames = call.getNamedExamples()
        val exampleNamesInUse = call.getNamedExamplesInUse()

        for(e in exampleNamesInUse){
            /*
                TODO this would not consider possible special cases (eg when have anyOf constraints) in which
                same example name could appear in different subtrees of same ChoiceGene...
                bit tricky to handle... not sure if really a good ROI in trying to handle it now...
             */
            if(e.value != allExampleNames[e.key]){
                continue
            }

            val target = idMapper.getNamedExampleId(call.id, e.key, status ?: 0)
            fv.coverTarget(idMapper.handleLocalTarget(target))
        }

        handleTargetsOnBodyResponse(fv, call, result)
    }

    private fun handleTargetsOnBodyResponse(
        fv: FitnessValue,
        call: RestCallAction,
        result: RestCallResult
    ) {
        val status = result.getStatusCode()
        val success = StatusGroup.G_2xx.isInGroup(status)

        val prefix = "RESPONSE_BODY_PAYLOAD_${call.id}_"

        //body payload type in response
        fv.coverTarget(idMapper.handleLocalTarget("${prefix}TYPE_${result.getBodyType()}"))

        if (success && result.getBodyType()?.isCompatible(MediaType.APPLICATION_JSON_TYPE) == true) {

            val body = result.getBody()
            if(body.isNullOrBlank()){
                //TODO is this fine, or can be considered an issue?
                return
            }

            val payload = try {
                JsonSupport.JACKSON.readTree(body)
            } catch (e: JsonProcessingException) {
                log.warn("Failed in processing response body: ${e.message}")
                return
            } catch (e: JsonMappingException) {
                //TODO likely would need a new fault category for this
                return
            }

            if(payload == null){
                //can this be possible?
                log.warn("Read JSON is not blank, and parsing didn't crash. Still, marshalled payload was empty: $body")
                return
            }

            if(payload.isArray){
                val size = payload.size()

                if(size == 0){
                    fv.coverTarget(idMapper.handleLocalTarget("${prefix}ARRAY_EMPTY"))
                } else {
                    fv.coverTarget(idMapper.handleLocalTarget("${prefix}ARRAY_NOT_EMPTY"))
                }
            }
        }
    }

    private fun handleAdditionalStatusTargetDescription(
        result: RestCallResult,
        fv: FitnessValue,
        status: Int,
        name: String,
        indexOfAction: Int,
        location5xx: String?
    ) {
        /*
           Objectives for results on endpoints.
           Problem: we might get a 4xx/5xx, but then no gradient to keep sampling for
           that endpoint. If we get 2xx, and full coverage, then no gradient to try
           to keep sampling that endpoint to get a 5xx
        */
        val okId = idMapper.handleLocalTarget("HTTP_SUCCESS:$name")
        val faultId = idMapper.handleLocalTarget("HTTP_FAULT:$name")

        //OK -> 5xx being better than 4xx, as code executed
        //FAULT -> 4xx worse than 2xx (can't find bugs if input is invalid)
        if (status in 200..299) {
            fv.updateTarget(okId, 1.0, indexOfAction)
            fv.updateTarget(faultId, 0.5, indexOfAction)
        } else if (status in 400..499) {
            fv.updateTarget(okId, 0.1, indexOfAction)
            fv.updateTarget(faultId, 0.1, indexOfAction)
        } else if (status in 500..599) {
            fv.updateTarget(okId, 0.5, indexOfAction)
            fv.updateTarget(faultId, 1.0, indexOfAction)
        }

        if (status == 500){
            if( config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_STATUS_500)) {
                /*
                    500 codes "might" be bugs. To distinguish between different bugs
                    that crash the same endpoint, we need to know what was the last
                    executed statement in the SUT.
                    So, we create new targets for it.

                    However, such info is missing in black-box testing
                */
                Lazy.assert { location5xx != null || config.blackBox }

                val postfix = if (location5xx == null) name else "${location5xx!!} $name"
                val descriptiveId = idMapper.getFaultDescriptiveId(DefinedFaultCategory.HTTP_STATUS_500,postfix)
                val bugId = idMapper.handleLocalTarget(descriptiveId)
                fv.updateTarget(bugId, 1.0, indexOfAction)

                result.addFault(DetectedFault(DefinedFaultCategory.HTTP_STATUS_500, name,location5xx))
            } else  {
                LoggingUtil.uniqueUserInfo("Found endpoints with status code 500. But those are not marked as fault,  as HTTP 500 fault detection has been disabled.")
            }
        }
    }


    /**
     * @return whether the call was OK. Eg, in some cases, we might want to stop
     * the test at this action, and do not continue
     */
    protected fun handleRestCall(
        a: RestCallAction,
        all: List<RestCallAction>,
        actionResults: MutableList<ActionResult>,
        chainState: MutableMap<String, String>,
        cookies: Map<String, List<NewCookie>>,
        tokens: Map<String, String>,
        fv: FitnessValue
    ): Boolean {

        searchTimeController.waitForRateLimiter()

        val rcr = RestCallResult(a.getLocalId())
        actionResults.add(rcr)

        //before the call, as a content type might have got a 415 after this action was sampled/mutated
        bodyContentTypeService.repair(a)

        val appliedLink = handleLinks(a, all,actionResults)

        val response = try {
            val call = createInvocation(a, chainState, cookies, tokens)

            TimeUtils.measureTimeMillis(
                { t, res ->
                    rcr.setResponseTimeMs(t)
                    executionStats.record(a.id, t)
                },
                {
                    call.invoke()
                }
            )

        } catch (e: ProcessingException) {

            log.debug("There has been an issue in the evaluation of a test: ${e.message}", e)

            /*
                this could have happened for example if call ends up in an infinite redirection loop.
                However, as we no longer follow 3xx automatically, it should not happen anymore
             */
            when {
                TcpUtils.isTooManyRedirections(e) -> {
                    rcr.setInfiniteLoop(true)
                    rcr.setErrorMessage(e.cause!!.message!!)
                    return false
                }

                TcpUtils.isTimeout(e) -> {
                    /*
                        This is very tricky. In theory it shouldn't happen that a REST call
                        does timeout (eg 10 seconds). But it might happen due to glitch,
                        or if very slow hardware. If it is a glitch, we do not want to
                        kill whole EM process, as might not happen again. If it is a
                        constant, we want to avoid using such test if possible, as it
                        would kill performance.
                        In any case, a generated test should never check assertions on time,
                        eg expect that a is SocketTimeoutException thrown. Not only because
                        maybe it was just a glitch, but also because the test might be run
                        on different machines (remote CI vs local development PC) with
                        different performance (and so the test would become flaky)
                     */
                    rcr.setTimedout(true)
                    statistics.reportTimeout()
                    return false
                }

                TcpUtils.isOutOfEphemeralPorts(e) -> {
                    /*
                        This could happen if for any reason we run out of ephemeral ports.
                        In such a case, we wait X seconds, and try again, as OS might have released ports
                        meanwhile.
                        And while we are at it, let's release any hanging network resource
                     */
                    client.close() //make sure to release any resource
                    client = HttpClientFactory.createTrustingJerseyClient(false, config.tcpTimeoutMs)

                    TcpUtils.handleEphemeralPortIssue()

                    createInvocation(a, chainState, cookies, tokens).invoke()
                }

                TcpUtils.shouldBeSafeToResend(e) -> {
                    /*
                        This could be sporadic, if client is reusing a socket that was closed
                        by SUT without Jersey not realizing it yet.
                        In this case, we just try again without recreating the client.
                     */
                    try{
                        createInvocation(a, chainState, cookies, tokens).invoke()
                    } catch (k: ProcessingException) {
                        log.warn("Failed to repeat call when no HTTP response: ${k.cause!!.message}")
                        rcr.setTcpProblem(true)
                        return false
                    }
                }

                TcpUtils.isStreamClosed(e) || TcpUtils.isEndOfFile(e)  -> {
                    log.warn("TCP connection to SUT problem: ${e.cause!!.message}")
                    rcr.setTcpProblem(true)
                    return false
                }

                TcpUtils.isInvalidHttpResponse(e) -> {
                    // this can happen if API sends back an invalid status code.
                    rcr.setInvalidHTTP(true)
                    return false
                }

                config.blackBox && TcpUtils.isRefusedConnection(e) -> {
                    /*
                        This might happen if we have wrong info of API location, eg host/servers in
                        the schema are wrong or static with hardcoded TCP ports
                     */
                    throw SutProblemException(
                        "Failed to connect API with TCP." +
                                " Is the API up and running at '${getBaseUrl()}' ?" +
                                " If not, the location can be overridden with --base"
                    )
                }

                TcpUtils.isNotSupportingSSL(e)  && getBaseUrl().startsWith("https",true)-> {
                    throw SutProblemException(
                        "SSL error when connecting to API via HTTPS protocol at '${getBaseUrl()}': ${e.message}" +
                                "\n Are you sure you were not supposed to use HTTP?" +
                                " Perhaps you meant '${getBaseUrl().replace("https:", "http:")}' ?" +
                                "\n Otherwise it might be that SSL is misconfigured in the API."
                    )
                }

                TcpUtils.isUnknownHost(e) -> {
                    throw SutProblemException(
                        "Unknown host: ${URL(getBaseUrl()).host}\n" +
                                " Are you sure you did not misspell it?"
                    )
                }

                TcpUtils.isInternalError(e) -> {
                    throw RuntimeException(
                        "Internal bug with EvoMaster when making a HTTP call toward ${a.resolvedPath()}",
                        e
                    )
                }

                else -> throw e
            }
        }

        val statusCode = response.status
        if(statusCode == 415){
            bodyContentTypeService.reportUnsupported(a)
        }
        if(statusCode == 429){
            /*
                Very, very tricky to handle.
                If "Too Many Requests", we need to wait, and retry.
                If still fails, it becomes a source of flakiness.
                Also, if there is a rate-limiter, executing final test suite might
                have very high chances to be flaky if many tests are generated.
                Currently we do not handle retry in generated tests...
                TODO is it something worth to add? sounds complicated...
             */
            LoggingUtil.getInfoLogger().warn("Hit a rate-limiter. Received a response with 429 'Too Many Requests'.")

            val detailedMessage = "A 429 'Too Many Requests' was encountered." +
                    " If you are fuzzing an API, it is strongly recommended to disable the rate limiter, if possible," +
                    " as it hinders how many test cases the fuzzer can evaluate in the same amount of time."
            warningsAggregator.addWarning(GeneralWarning(WarningCategory.SUT,detailedMessage))

            val retryAfter = response.getHeaderString("Retry-After")
            val delay = if(retryAfter == null){
                config.defaultDelayInSecondsFor429
            } else {
                val k = TimeUtils.getTimeToWaitInSeconds(retryAfter)
                if(k < 0){
                    //invalid value
                    config.defaultDelayInSecondsFor429
                } else {
                    k
                }
            }.toLong()

            // release the connection before waiting, as the 429 body is never read
            response.close()

            LoggingUtil.getInfoLogger().warn("Going to wait $delay seconds before trying again")
            val hasWaited = searchTimeController.waitUpToSeconds(delay)

            if(hasWaited){
                actionResults.removeLast()
                //recursion
                return handleRestCall(a, all, actionResults, chainState, cookies, tokens, fv)
            } else {
                return false
            }
        }


        rcr.setStatusCode(statusCode)
        rcr.setLocation(response.location?.toString())
        if(response.getHeaderString("allow") != null) {
            rcr.setAllow(response.allowedMethods.joinToString(","))
        }
        rcr.setAppliedLink(appliedLink)
        rcr.setHeaders(response.stringHeaders)

        handlePossibleConnectionClose(response)

        try {
            if (response.hasEntity()) {
                if (response.mediaType != null) {
                    rcr.setBodyType(response.mediaType)
                }
                /*
                    FIXME should read as byte[]
                 */
                try {
                    val body = response.readEntity(String::class.java)

                    if (body.length < configuration.maxResponseByteSize) {
                        rcr.setBody(body)
                    } else {
                        LoggingUtil.uniqueWarn(
                            log,
                            "A very large response body was retrieved from the endpoint '${a.path}'." +
                                    " If that was expected, increase the 'maxResponseByteSize' threshold" +
                                    " in the configurations."
                        )
                        rcr.setTooLargeBody(true)
                    }
                } catch (e: OutOfMemoryError) {
                    /*
                        internal classes in JVM can throw this error directly, like
                        jdk.internal.util.ArraysSupport.hugeLength(...)
                        see:
                        https://github.com/WebFuzzing/EvoMaster/issues/449
                     */
                    LoggingUtil.uniqueWarn(
                        log,
                        "An extremely large response body was retrieved from the endpoint '${a.path}'." +
                                " So large that it cannot be handled inside the JVM in which EvoMaster is running."
                    )
                    rcr.setTooLargeBody(true)
                }
            }
        } catch (e: Exception) {

            if (e is ProcessingException && TcpUtils.isTimeout(e)) {
                rcr.setTimedout(true)
                statistics.reportTimeout()
                return false
            } else {
                log.warn("Failed to parse HTTP response: ${e.message}")
            }
        } finally {
            // a body that decodes to nothing (eg an empty gzip stream) is never read, and would keep its pooled connection
            response.close()
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.SCHEMA_INVALID_RESPONSE)){
            handleSchemaOracles(a, rcr, fv)
        } else {
            LoggingUtil.uniqueUserInfo("Schema oracles disabled via configuration")
        }

        val handledSavedLocation = handleSaveLocation(a, rcr, chainState)

        if(config.isEnabledAIModelForResponseClassification()) {
            responseClassifier.updateModel(a, rcr)
        }

        if (config.isEnabledFaultCategory(DefinedFaultCategory.SECURITY_SSRF)) {
            if (ssrfAnalyser.anyCallsMadeToHTTPVerifier(a)) {
                rcr.setVulnerableForSSRF(true)
            }
        }

        if(config.useSuccessDataPool && StatusGroup.G_2xx.isInGroup(statusCode)){
            handleSuccessDataPool(a)
        }

        return handledSavedLocation
    }

    private fun handleSuccessDataPool(a: RestCallAction) {

        a.seeAllGenes()
            .filterIsInstance<StringGene>()
            .filter{it.staticCheckIfImpactPhenotype()}
            .forEach {
                dataPool.addValueFromSuccesses(it.getVariableName(), it.value)
            }
    }

    private fun handleSchemaOracles(
        a: RestCallAction,
        rcr: RestCallResult,
        fv: FitnessValue
    ) {
        if (!config.schemaOracles
            || !schemaOracle.canValidate()
            || a.id == CALL_TO_SWAGGER_ID
            || !callGraphService.isDeclared(a.verb,a.path)
            ) {
            return
        }

        val report = try{
            schemaOracle.handleSchemaOracles(a.resolvedOnlyPath(), a.verb, rcr)
        }catch (e:Exception){
            log.warn("Failed to handle response validation for ${a.getName()}." +
                    " This might be a bug in EvoMaster, or in one of the third-party libraries it uses." +
                    " Error: ${e.message}")
            return
        }

        val onePerType = report.messages
            .groupBy { it.key }
            .filter {
                /*
                  FIXME this is due to bug in library.
                  see disabled test in [RestSchemaOraclesTest]
                 */
                it.key != "validation.response.body.schema.additionalProperties"
            }
            .map { (key, value) -> value.first() }

        onePerType.forEach {

            val discriminant = a.getName() + " -> " + it.key
            val scenarioId = idMapper.handleLocalTarget(
                idMapper.getFaultDescriptiveId(DefinedFaultCategory.SCHEMA_INVALID_RESPONSE, discriminant)
            )
            fv.updateTarget(scenarioId, 1.0, a.positionAmongMainActions())
            val fault = DetectedFault(
                DefinedFaultCategory.SCHEMA_INVALID_RESPONSE,
                a.getName(),
                "Type: ${it.key}",
                it.message?.replace("\n", " ")
            )
            rcr.addFault(fault)
        }

    }


    private fun handleLinks(
        a: RestCallAction,
        all: List<RestCallAction>,
        actionResults: List<ActionResult>
    ) : Boolean {
        val index = all.indexOfFirst { it.getLocalId() == a.getLocalId() }
        if(index < 0){
            throw IllegalStateException("Bug: input REST call action is not present in 'all' list")
        }

        val reference = a.backwardLinkReference
            //nothing to do
            ?: return false

        /*
            Recall we cannot use localId to specify the backward link (as those are not defined yet when links are
            created).
            The "id" just represents the type, and there could be several of them in a test.
            So, here we look at previous actions (ie all before "index"), and take the closest to index
         */
        val previous = all.take(index)
            .find { action ->
                reference.sourceActionId == action.id
                // not only must be of right kind, but also return right status code
                &&
                (actionResults.find { it.sourceLocalId == action.getLocalId() } as RestCallResult?)
                    ?.getStatusCode() == reference.statusCode
            }
            //could happen if mutation (unless we force updating broken links), but never on sampling
            //TODO should handle this
            ?: return false
        val link = previous.links.find { it.id == reference.sourceLinkId }
            ?: throw IllegalStateException("Bug: endpoint ${previous.id} has no link of type ${reference.sourceLinkId}")

        val result = actionResults.find { it.sourceLocalId == previous.getLocalId() } as RestCallResult?
            // in theory, this branch is unreachable, as otherwise previous would had been null
            ?: throw IllegalArgumentException("No action result for ${previous.getLocalId()}")

        val modified = RestLinkValueUpdater.update(a,link,previous,result)
        if(modified){
            reference.actualSourceActionLocalId = previous.getLocalId()
        } else{
            reference.actualSourceActionLocalId = null
        }
        return modified
    }


    private fun createInvocation(
        a: RestCallAction,
        chainState: MutableMap<String, String>,
        cookies: Map<String, List<NewCookie>>,
        tokens: Map<String, String>
    ): Invocation {

        val baseUrl = getBaseUrl()

        val path = a.resolvedPath()

        val locationHeader = if (a.usePreviousLocationId != null) {
            val lh = chainState[locationName(a.usePreviousLocationId!!)]
            if (lh == null) {
                //throw IllegalStateException("Call expected a missing chained 'location'")
                log.warn(
                    "Possible bug in EvoMaster. Call expected a missing chained 'location'." +
                            " Action ${a.getName()} -> id ${a.usePreviousLocationId} with name ${locationName(a.usePreviousLocationId!!)}." +
                            " Current chained states: ${chainState.entries.joinToString(" | ")} ."
                )
                //shouldn't happen in tests... but let's not crash whole EM for it
                assert(false)
            }
            lh
        } else {
            null
        }

        val fullUri = EMTestUtils.resolveLocation(locationHeader, baseUrl + path)!!
            .let {
                /*
                    TODO this will be need to be done properly, and check if
                    it is or not a valid char.
                    Furthermore, likely needed to be done in resolveLocation,
                    or at least check how RestAssured would behave
                    TODO update RestPathTest, check TODO there, once fixed
                 */
                //it.replace("\"", "")
                //FIXME outputFormat shouldn't really be used here
                //FIXME in resolveLocation
                GeneUtils.applyEscapes(it, GeneUtils.EscapeMode.URI, configuration.outputFormat)
            }

        Lazy.assert { URI.create(fullUri).isAbsolute }

        val builder = try {
            if (a.produces.isEmpty()) {
                log.debug("No 'produces' type defined for {}", path)
                client.target(fullUri).request("*/*")

            } else {
                /*
                TODO: This only considers the first in the list of produced responses
                This is fine for endpoints that only produce one type of response.
                Could be a problem in future
            */
                client.target(fullUri).request(a.produces.first())
            }
        } catch (e: Exception) {
            /*
                FIXME we need to solve this issue somehow, as location values might be invalid...
                but i guess that should be done in resolveLocation
             */
            throw RuntimeException("""
                Failed to build HTTP invocation. 
                Resolved path: $path
                Location header: $locationHeader
                Resolved location: $fullUri
                Error: ${e.message}
            """.trimIndent(), e)
        }

        handleHeaders(a, builder, cookies, tokens)

        /*
            TODO: need to handle "accept" of returned resource
         */


        val body = a.parameters.find { p -> p is BodyParam } as BodyParam?
        val forms = a.getBodyFormData()

        if (body != null && forms != null) {
            throw IllegalStateException("Issue in OpenAPI configuration: both Body and FormData definitions in the same endpoint")
        }

        val bodyEntity = if (body != null) {
            val mode = when {
                body.isJson() -> GeneUtils.EscapeMode.JSON
                body.isXml() -> GeneUtils.EscapeMode.XML
                body.isForm() -> GeneUtils.EscapeMode.X_WWW_FORM_URLENCODED
                body.isTextPlain() -> GeneUtils.EscapeMode.TEXT
                body.isMultipartSupported() -> GeneUtils.EscapeMode.MULTIPART_FORM_DATA
                else -> {
                    LoggingUtil.uniqueWarn(log,"Cannot handle body type: " + body.contentType() + "." +
                            " It will be treated as TEXT.")
                    GeneUtils.EscapeMode.TEXT
                }
            }

            val stringToBeSent = body.getRawStringToBeSent(mode = mode, targetFormat = configuration.outputFormat)
            Entity.entity(
                //multipart is rendered one char per byte, to be able to send binary files
                if (mode == GeneUtils.EscapeMode.MULTIPART_FORM_DATA) stringToBeSent.toByteArray(StandardCharsets.ISO_8859_1)
                else stringToBeSent,
                //includes the boundary for multipart
                body.contentTypeHeader()
            )
        } else if (forms != null) {
            Entity.entity(forms, MediaType.APPLICATION_FORM_URLENCODED_TYPE)
        } else {
            null
        }

        /*
            TODO
            handling of empty body has been a shit show.
            Before, Jersey would crash if left emtpy on PUT/PATCH/POST (which is wrong).
            so, had to force empty bodies, which would lead to 415 when wrong type.
            but, after upgrading, removing that wrong code was possible, but it leads to another issue:
            for some server frameworks, might still expect 'Content-length: 0', which doesn't
            seem possible to force in Jersey... :(
            in those cases, then some servers might return a 411 :(
            this happened when we were supporting C# in WB.
            TODO should check if still a problem. if so, should reproduce and try fix
         */

        val invocation = when (a.verb) {
            /*
                As of RFC 9110 it is allowed to have bodies for GET and DELETE, albeit in special cases.
                https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.1-6
             */
            HttpVerb.GET -> builder.build("GET", bodyEntity)
            HttpVerb.DELETE -> builder.build("DELETE", bodyEntity)
            HttpVerb.POST -> builder.buildPost(bodyEntity)
            HttpVerb.PUT -> builder.buildPut(bodyEntity)
            HttpVerb.PATCH -> builder.build("PATCH", bodyEntity)
            HttpVerb.OPTIONS -> builder.build("OPTIONS")
            HttpVerb.HEAD -> builder.build("HEAD")
            HttpVerb.TRACE -> builder.build("TRACE")
        }
        return invocation
    }


    protected fun handleSaveLocation(
        a: RestCallAction,
        rcr: RestCallResult,
        chainState: MutableMap<String, String>
    ): Boolean {
        if (a.saveCreatedResourceLocation) {

            val status = rcr.getStatusCode()

            if (!StatusGroup.G_2xx.isInGroup(status)) {
                /*
                    If this failed, and following actions require the "location" header
                    of this call, there is no point whatsoever to continue evaluating
                    the remaining calls
                 */
                rcr.stopping = true
                return false
            }

            val name = locationName(a.creationLocationId())
            var location = rcr.getLocation()

            if (location == null) {
                /*
                    Excluding bugs, this might happen if API was
                    designed to return the created resource, from
                    which an "id" can be extracted.
                    This is usually not a good practice, but it can
                    happen. So, here we "heuristically" (cannot be 100% sure)
                    check if this is indeed the case
                 */
                val id = rcr.getResourceId()

                if (id != null) {

                    //FIXME tmp fix. need to be handled properly, also in generated tests with test-utils-*
                    val escapedId = URLEncoder.encode(id.value, StandardCharsets.UTF_8)
                        .replace("+", "%20");

                    location = callGraphService.resolveLocationForChildOperationUsingCreatedResource(a,escapedId)
                    if(location != null) {
                        /*
                            FIXME this case seems ignored in RestTestCaseWriter.handleLocationHeader.
                            Need proper handling + E2E for all these cases
                         */
                        rcr.setHeuristicsForChainedLocation(true)
                    }
                }
            }

            //save location for the following REST calls
            chainState[name] = location ?: ""
        }
        return true
    }




    private fun locationName(id: String): String {
        return "location_$id"
    }

    /**
     * WARNING: possible side-effects on input parameters, eg actionResults
     */
    protected fun restActionResultHandling(
        individual: RestIndividual,
        targets: Set<Int>,
        allTargets: Boolean,
        fullyCovered: Boolean,
        descriptiveIds: Boolean,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ): TestResultsDto? {

        if (actionResults.any { it is RestCallResult && it.getTcpProblem() }) {
            /*
                If there are socket issues, we avoid trying to compute any coverage.
                The caller might restart the SUT and try again.
                Hopefully, this should be just a glitch...
                TODO if we see this happening often, we need to find a proper solution.
                For example, we could re-run the test, and see if this one always fails,
                while others in the archive do pass.
                It could be handled specially in the archive.
             */
            return null
        }

        val dto = updateFitnessAfterEvaluation(targets, allTargets, fullyCovered, descriptiveIds, individual, fv)
            ?: return null

        handleExtra(dto, fv)

        handleFurtherFitnessFunctions(fv)

        val wmStarted = handleExternalServiceInfo(individual, fv, dto.additionalInfoList)
        if(wmStarted){
            /*
                Quite tricky... if a WM instance was started as part of this test case evaluation,
                then the results are invalid, as they are based on WM not being there.

                For the first time when an external web service call detected core will
                  start initiating WM for it. Next time during the search subsequent tests will pass.
                  Although in [HostnameResolutionActionEMTest] we end up having test cases which captures
                  the first-time cases. To avoid this we're skipping those test where external web service
                  call detected but there is no active WM running.
                  We can issue [deathSentence] to the individual at this point.

                FIXME: actually not necessary... better to default on IP address in which nothing is running,
                ie, 127.0.0.2, so we can cover the case of HostnameResolutionActionEMTest.
                no need to give a death sentence here


             */
            //cannot return null here, as otherwise SUT gets restarted
             //return null
            actionResults.forEach { it.deathSentence = true }
        }

        if (epc.isInSearch()) {
            if (config.expandRestIndividuals) {
                expandIndividual(individual, dto.additionalInfoList, actionResults)
            }

            if (config.isEnabledTaintAnalysis()) {
                Lazy.assert { actionResults.size == dto.additionalInfoList.size }
                //TODO add taint analysis for resource-based solution
                TaintAnalysis.doTaintAnalysis(
                    individual,
                    dto.additionalInfoList,
                    randomness,
                    config
                )
            }
        }

        analyzeResponseData(fv,individual,actionResults,dto.additionalInfoList)

        return dto
    }


    protected fun analyzeResponseData(
        fv: FitnessValue,
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        additionalInfoList: List<AdditionalInfoDto>
    ) {
        handleResponseTargets(
            fv,
            individual.seeAllActions().filterIsInstance<RestCallAction>(),
            actionResults,
            additionalInfoList
        )

        if (config.useResponseDataPool) {
            recordResponseData(individual, actionResults.filterIsInstance<RestCallResult>())
        }

        //TODO likely would need to consider SEEDED as well in future
        if(config.security && individual.sampleType == SampleType.SECURITY){
            securityOracle.analyzeSecurityProperties(individual,actionResults,fv)
        }

        //TODO likely would need to consider SEEDED as well in future
        if(config.httpOracles && individual.sampleType == SampleType.HTTP_SEMANTICS){
            analyzeHttpSemantics(individual, actionResults, fv)
        }


//         This oracle should only be considered for Black-Box testing.
//         In White-Box testing, instrumentation may affect execution time,
//         especially for CPU-bound APIs.
        if(config.httpOracles && config.blackBox && config.isEnabledFaultCategory(ExperimentalFaultCategory.HTTP_TIMEOUT)){
            handleTimeout(individual, actionResults, fv)
        }
    }

    /**
     * A timeout is treated as a fault: the SUT should rather answer quickly (eg 202 with a
     * Location header for long computations) instead of hanging until the client gives up.
     */
    private fun handleTimeout(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        val actions = individual.seeMainExecutableActions()

        for (index in actions.indices) {
            val a = actions[index]
            val r = actionResults.find { it.sourceLocalId == a.getLocalId() } as RestCallResult? ?: continue
            if (!r.getTimedout()) continue

            val category = ExperimentalFaultCategory.HTTP_TIMEOUT
            val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, a.getName()))
            fv.updateTarget(scenarioId, 1.0, index)
            r.addFault(DetectedFault(category, a.getName(), null))
        }
    }

    private fun analyzeHttpSemantics(individual: RestIndividual, actionResults: List<ActionResult>, fv: FitnessValue) {
        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_NONWORKING_DELETE)) {
            handleDeleteShouldDelete(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_REPEATED_CREATE_PUT)) {
            handleRepeatedCreatePut(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_SIDE_EFFECTS_FAILED_MODIFICATION)) {
            handleFailedModification(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_PARTIAL_UPDATE_PUT)) {
            handlePartialUpdatePut(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_MISLEADING_CREATE_PUT)) {
            handleMisleadingCreatePut(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_NON_IDEMPOTENT_PUT)) {
            handleNonIdempotentPut(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_INVALID_LOCATION)) {
            handleInvalidLocation(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.SCHEMA_INVALID_ALLOW)) {
            handleInvalidAllow(individual, actionResults, fv)
        }

        if(config.isEnabledFaultCategory(DefinedFaultCategory.HTTP_INVALID_MERGE_PATCH)) {
            handleInvalidMergePatch(individual, actionResults, fv)
        }
    }

    /**
     * Check any OPTIONS call, regardless of its position. The Allow header must match
     * the verbs declared in the schema (ignoring OPTIONS and HEAD). Two faults, both
     * reported under HTTP_INVALID_ALLOW:
     * - extra: a verb is allowed but not declared in the schema
     * - missing: a verb is declared in the schema but absent from the Allow header
     */
    private fun handleInvalidAllow(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        val actions = individual.seeMainExecutableActions()

        for (index in actions.indices) {
            val a = actions[index]
            if (a.verb != HttpVerb.OPTIONS) continue

            val r = actionResults.find { it.sourceLocalId == a.getLocalId() } as RestCallResult? ?: continue
            // The Allow header can only be trusted on an authorized, successful response.
            // On non-2xx (eg 401/403/404) it may be absent or reflect an error, so skip it.
            if (!StatusGroup.G_2xx.isInGroup(r.getStatusCode())) continue
            // The Allow header is not mandatory in an OPTIONS response
            // (see https://httpwg.org/specs/rfc9110.html#OPTIONS), so if it is
            // missing we cannot conclude anything, ie it is not a fault.
            val allowed = r.getAllowedVerbs() ?: continue

            // listed in Allow but not declared in the schema
            val extra = allowed.filter {
                it != HttpVerb.OPTIONS && it != HttpVerb.HEAD && !callGraphService.isDeclared(it, a.path)
            }.sorted()
            // declared in the schema but not listed in Allow
            val missing = HttpVerb.values().filter {
                it != HttpVerb.OPTIONS && it != HttpVerb.HEAD && callGraphService.isDeclared(it, a.path) && it !in allowed
            }
            if (extra.isEmpty() && missing.isEmpty()) continue

            val category = DefinedFaultCategory.SCHEMA_INVALID_ALLOW
            val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, a.getName()))
            fv.updateTarget(scenarioId, 1.0, index)
            val localMessage = listOfNotNull(
                extra.takeIf { it.isNotEmpty() }?.let { "extra verbs: $it" },
                missing.takeIf { it.isNotEmpty() }?.let { "missing verbs: $it" }
            ).joinToString("; ")
            r.addFault(DetectedFault(category, a.getName(), null, localMessage))
        }
    }

    private fun handleFailedModification(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        // covers normal / 401 / 403 cases: GET 2xx → PUT|PATCH 4xx → GET 2xx (fields unchanged)
        val hasSideEffect = HttpSemanticsOracle.hasSideEffectFailedModification(individual, actionResults)
        // covers the 404 special case: GET 404 → PUT|PATCH 404 → GET (must still be 404)
        val hasSideEffect404 = HttpSemanticsOracle.hasSideEffectIn404Modification(individual, actionResults)

        if (!hasSideEffect && !hasSideEffect404) {
            return
        }

        val putOrPatch = individual.seeMainExecutableActions().filter {
            it.verb == HttpVerb.PUT || it.verb == HttpVerb.PATCH
        }.last()

        val category = DefinedFaultCategory.HTTP_SIDE_EFFECTS_FAILED_MODIFICATION
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, putOrPatch.getName()))
        fv.updateTarget(scenarioId, 1.0, individual.seeMainExecutableActions().lastIndex)

        val ar = actionResults.find { it.sourceLocalId == putOrPatch.getLocalId() } as RestCallResult?
            ?: return
        ar.addFault(DetectedFault(category, putOrPatch.getName(), null))
    }

    private fun handleRepeatedCreatePut(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {

        val issues = HttpSemanticsOracle.hasRepeatedCreatePut(individual,actionResults)
        if(!issues){
            return
        }

        val put = individual.seeMainExecutableActions().last()

        val category = DefinedFaultCategory.HTTP_REPEATED_CREATE_PUT
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, put.getName())
        )
        fv.updateTarget(scenarioId, 1.0, individual.seeMainExecutableActions().lastIndex)

        val ar = actionResults.find { it.sourceLocalId == put.getLocalId() } as RestCallResult?
            ?: return
        ar.addFault(DetectedFault(category, put.getName(), null))
    }

    private fun handleDeleteShouldDelete(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        val res = HttpSemanticsOracle.hasNonWorkingDelete(individual, actionResults)

        if(res.checkingDelete){
            //even if no fault found, it is useful to have such test for readability and for validation
            val scenarioId = idMapper.handleLocalTarget("checkdelete:${res.name}")
            fv.updateTarget(scenarioId, 1.0, res.index)
        }

        if(res.nonWorking) {
            val category = DefinedFaultCategory.HTTP_NONWORKING_DELETE
            val scenarioId = idMapper.handleLocalTarget(
                idMapper.getFaultDescriptiveId(category, res.name)
            )
            fv.updateTarget(scenarioId, 1.0, res.index)

            val delete = individual.seeMainExecutableActions()[res.index]
            val ar = actionResults.find { it.sourceLocalId == delete.getLocalId() } as RestCallResult?
                ?: return
            ar.addFault(DetectedFault(category, res.name, null))
        }
    }

    private fun handlePartialUpdatePut(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        val schemaHolder = (sampler as AbstractRestSampler).schemaHolder
        val mismatch = HttpSemanticsOracle.mismatchedPutResponse(individual, actionResults, schemaHolder)
        if (mismatch == null) return

        val put = individual.seeMainExecutableActions().filter { it.verb == HttpVerb.PUT }.last()

        val category = DefinedFaultCategory.HTTP_PARTIAL_UPDATE_PUT
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, put.getName()))
        fv.updateTarget(scenarioId, 1.0, individual.seeMainExecutableActions().lastIndex)

        val ar = actionResults.find { it.sourceLocalId == put.getLocalId() } as RestCallResult? ?: return
        ar.addFault(DetectedFault(category, put.getName(), null, "Issue: $mismatch"))
    }

    private fun handleInvalidMergePatch(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        if (!HttpSemanticsOracle.hasInvalidMergePatch(individual, actionResults)) return

        val patch = individual.seeMainExecutableActions().filter { it.verb == HttpVerb.PATCH }.last()

        val category = DefinedFaultCategory.HTTP_INVALID_MERGE_PATCH
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, patch.getName()))
        fv.updateTarget(scenarioId, 1.0, individual.seeMainExecutableActions().lastIndex)

        val ar = actionResults.find { it.sourceLocalId == patch.getLocalId() } as RestCallResult? ?: return
        ar.addFault(DetectedFault(category, patch.getName(), null))
    }

    private fun handleMisleadingCreatePut(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        if (!HttpSemanticsOracle.hasMisleadingCreatePut(individual, actionResults)) return

        val put = individual.seeMainExecutableActions().last()

        val category = DefinedFaultCategory.HTTP_MISLEADING_CREATE_PUT
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, put.getName()))
        fv.updateTarget(scenarioId, 1.0, individual.seeMainExecutableActions().lastIndex)

        val ar = actionResults.find { it.sourceLocalId == put.getLocalId() } as RestCallResult? ?: return
        ar.addFault(DetectedFault(category, put.getName(), null))
    }

    private fun handleNonIdempotentPut(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        if (!HttpSemanticsOracle.hasNonIdempotentPut(individual, actionResults)) return

        val actions = individual.seeMainExecutableActions()
        // sequence ends with: PUT, GET, PUT, GET — flag the 2nd PUT as the offending action
        val secondPut = actions[actions.size - 2]

        val category = DefinedFaultCategory.HTTP_NON_IDEMPOTENT_PUT
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, secondPut.getName()))
        fv.updateTarget(scenarioId, 1.0, actions.size - 2)

        val ar = actionResults.find { it.sourceLocalId == secondPut.getLocalId() } as RestCallResult? ?: return
        ar.addFault(DetectedFault(category, secondPut.getName(), null))
    }

    private fun handleInvalidLocation(
        individual: RestIndividual,
        actionResults: List<ActionResult>,
        fv: FitnessValue
    ) {
        if (!HttpSemanticsOracle.hasInvalidLocation(individual, actionResults)) return

        val actions = individual.seeMainExecutableActions()
        val creator = actions[actions.size - 2]

        val category = DefinedFaultCategory.HTTP_INVALID_LOCATION
        val scenarioId = idMapper.handleLocalTarget(idMapper.getFaultDescriptiveId(category, creator.getName()))
        fv.updateTarget(scenarioId, 1.0, actions.size - 2)

        val ar = actionResults.find { it.sourceLocalId == creator.getLocalId() } as RestCallResult? ?: return
        ar.addFault(DetectedFault(category, creator.getName(), null))
    }


    protected fun recordResponseData(individual: RestIndividual, actionResults: List<RestCallResult>) {

        for (res in actionResults) {
            val source = individual.seeAllActions().find { it.getLocalId() == res.sourceLocalId } as RestCallAction?
            if (source == null) {
                log.warn("Failed to analyze response. Cannot match response to source action")
                assert(false)//only break in tests
                continue
            }
            RestResponseFeeder.handleResponse(source, res, dataPool)
        }
    }



    /**
     * Based on info coming from SUT execution, register and start new WireMock instances.
     *
     * TODO push this thing up to hierarchy to EntepriseFitness
     *
     * @return whether there was side effect of starting new instance of WireMock
     */
    private fun handleExternalServiceInfo(
        individual: RestIndividual,
        fv: FitnessValue,
        infoDto: List<AdditionalInfoDto>
    ) : Boolean {

        /*
            Note: this info here is based from what connections / hostname resolving done in the SUT,
            via instrumentation.

            However, what is actually called on an already up and running WM instance from a previous call is
            done on WM directly, and it must be done at SUT call (as WM get reset there)
         */

        var wmStarted = false

        infoDto.forEachIndexed { index, info ->
            info.hostnameResolutionInfoDtos.forEach { hn ->

                val dns = HostnameResolutionInfo(
                    hn.remoteHostname,
                    hn.resolvedAddress
                )
                externalServiceHandler.addHostname(dns)

                if (dns.isResolved()) {
                    /*
                        We need to ask, are we in that special case in which a hostname was resolved but there is
                        no action for it?
                        that would represent a real website resolution, which we cannot allow in the generated tests.
                        for this reason, in instrumentation, we redirect toward a RESERVED IP address.
                        to guarantee such behavior in generated tests, where there is instrumentation, we need to modify
                        the genotype of this evaluated individual (without modifying its phenotype)
                     */
                    val actions = individual.seeActions(ActionFilter.ONLY_DNS) as List<HostnameResolutionAction>
                    if ((actions.isEmpty() || actions.none { it.hostname == hn.remoteHostname }) &&
                        // To avoid adding action for the local WM address in case of InetAddress used
                        // in the case study.
                        !externalServiceHandler.isWireMockAddress(hn.remoteHostname)
                    ) {
                        // OK, we are in that special case
                        val hra = HostnameResolutionAction(
                            hn.remoteHostname,
                            ExternalServiceSharedUtils.RESERVED_RESOLVED_LOCAL_IP
                        )
                        individual.addChildToGroup(hra, GroupsOfChildren.INITIALIZATION_DNS)
                        // TODO: Above line adds unnecessary tests at the end, which is
                        //  causing the created tests to fail.
                        //  Now handling in Mutator, removing existing actions with default IP address for the same hostname.

                    }
                }
            }

            info.externalServices.forEach { es ->

                /*
                    The info here is coming from SUT instrumentation
                 */

                val started = externalServiceHandler.addExternalService(
                    HttpExternalServiceInfo(
                        es.protocol,
                        es.remoteHostname,
                        es.remotePort
                    )
                )
                wmStarted = wmStarted || started
            }


            // register the external service info which re-direct to the default WM
//            fv.registerExternalRequestToDefaultWM(
//                index,
//                info.employedDefaultWM.associate { it ->
//                    val signature = getWMDefaultSignature(it.protocol, it.remotePort)
//                    it.remoteHostname to externalServiceHandler.getExternalService(signature)
//                }
//            )
        }

        return wmStarted
    }

    override fun getActionDto(action: Action, index: Int): ActionDto {
        val actionDto = super.getActionDto(action, index)
        // TODO: Need to move under ApiWsFitness after the GraphQL and RPC support is completed
        if (index == 0) {
            val individual = action.getRoot() as RestIndividual
            actionDto.localAddressMapping = individual
                .seeActions(ActionFilter.ONLY_DNS)
                .filterIsInstance<HostnameResolutionAction>()
                .associate { it.hostname to it.localIPAddress }
            actionDto.externalServiceMapping = externalServiceHandler.getExternalServiceMappings()
            actionDto.skippedExternalServices = externalServiceHandler.getSkippedExternalServices()
        }
        return actionDto
    }
}
