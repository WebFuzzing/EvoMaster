package org.evomaster.core.problem.rest.builder

import org.evomaster.core.problem.rest.data.MinimalFiles
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import io.swagger.parser.OpenAPIParser
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.Operation
import io.swagger.v3.oas.models.PathItem
import io.swagger.v3.oas.models.examples.Example
import io.swagger.v3.oas.models.media.ArraySchema
import io.swagger.v3.oas.models.media.JsonSchema
import io.swagger.v3.oas.models.media.MediaType
import io.swagger.v3.oas.models.media.ObjectSchema
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.parameters.Parameter
import io.swagger.v3.oas.models.responses.ApiResponse
import org.evomaster.client.java.instrumentation.shared.ClassToSchemaUtils.OPENAPI_COMPONENT_NAME
import org.evomaster.client.java.instrumentation.shared.ClassToSchemaUtils.OPENAPI_SCHEMA_NAME
import org.evomaster.client.java.instrumentation.shared.TaintInputName
import org.evomaster.core.EMConfig
import org.evomaster.core.Lazy
import org.evomaster.core.StaticCounter
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.parser.RegexHandler
import org.evomaster.core.problem.api.param.Param
import org.evomaster.core.problem.rest.data.Endpoint
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.data.RestPath
import org.evomaster.core.problem.rest.link.RestLink
import org.evomaster.core.problem.rest.param.*
import org.evomaster.core.problem.rest.schema.RestSchema
import org.evomaster.core.problem.rest.schema.SchemaLocation
import org.evomaster.core.problem.rest.schema.SchemaOpenAPI
import org.evomaster.core.problem.rest.schema.SchemaUtils
import org.evomaster.core.problem.util.ActionBuilderUtil
import org.evomaster.core.problem.util.HttpWsUtil
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.gene.*
import org.evomaster.core.search.gene.collection.*
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.datetime.DateTimeGene
import org.evomaster.core.search.gene.datetime.FormatForDatesAndTimes
import org.evomaster.core.search.gene.datetime.TimeGene
import org.evomaster.core.search.gene.interfaces.UserExamplesGene
import org.evomaster.core.search.gene.network.InetGene
import org.evomaster.core.search.gene.numeric.*
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.gene.wrapper.CustomMutationRateGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.evomaster.core.search.gene.placeholder.CycleObjectGene
import org.evomaster.core.search.gene.jsonpatch.JsonPatchDocumentGene
import org.evomaster.core.search.gene.placeholder.LimitObjectGene
import org.evomaster.core.search.gene.regex.RegexGene
import org.evomaster.core.search.gene.string.Base64StringGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.uri.UriGene
import org.evomaster.core.search.gene.uri.UrlHttpGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.gene.wrapper.NullableGene
import org.evomaster.core.utils.StringUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.math.BigInteger
import java.net.URI
import java.net.URISyntaxException
import java.util.*
import kotlin.math.max

/**
 * https://github.com/OAI/OpenAPI-Specification/blob/3.0.1/versions/3.0.1.md
 *
 *  Create actions from a OpenApi/Swagger schema.
 *  Must support both V2 and V3 specs.
 *
 */
object RestActionBuilderV3 {

    private val log: Logger = LoggerFactory.getLogger(RestActionBuilderV3::class.java)

    private val refCache = mutableMapOf<String, Gene>()

    /**
     * Key -> schema in the form "name: {...}"
     * Value -> object gene for it
     */
    private val dtoCache = mutableMapOf<String, Gene>()

    private val mapper = ObjectMapper()

    private fun buildOpenApiSchema(
        schemas: JsonNode,
        openApiVersion: String
    ): Pair<SchemaOpenAPI, RestSchema> {
        val root = mapper.createObjectNode()
        root.put("openapi", openApiVersion)
        root.putObject(OPENAPI_COMPONENT_NAME)
            .set<JsonNode>(OPENAPI_SCHEMA_NAME, schemas.deepCopy())

        val schemaText = mapper.writeValueAsString(root)
        val parsed = OpenAPIParser().readContents(schemaText, null, null)
        val currentSchema = SchemaOpenAPI(schemaText, parsed.openAPI, SchemaLocation.MEMORY)
        return currentSchema to RestSchema(currentSchema)
    }

    class Options(
        /**
         * presents whether apply name/text analysis on description and summary of rest action
         */
        @Deprecated("No longer maintained")
        val doParseDescription: Boolean = false,
        /**
         * Whether constraints should be considered and satisfied, eg min/max for numbers
         */
        val enableConstraintHandling: Boolean = true,
        /**
         * Purposely add invalid data, eg wrongly formatted dates.
         * TODO remove/deprecate once we support Robustness Testing
         */
        val invalidData: Boolean = false,

        val probUseDefault: Double = 0.0,

        val probUseExamples: Double = 0.0,

        /**
        If we are doing white-box testing, we might use advance techniques like taint analysis,
        which might impact how we design the chromosome.
        but, for black-box, they would not be useful
         */
        val usingWhiteBox: Boolean = true,

        val enableAdvancedFormats: Boolean = true,

        val inferFormatFromNames: Boolean = true,

        val enableJsonPatchSupport: Boolean = true,

        val enableXmlWithAttributesSupport: Boolean = true,

        val enableMultipartFormDataSupport: Boolean = false,

        val cycleDepth: Int = 1
    ){
        constructor(config: EMConfig): this(
            enableConstraintHandling = config.enableSchemaConstraintHandling,
            invalidData = config.allowInvalidData,
            probUseDefault = config.probRestDefault,
            probUseExamples = config.probRestExamples,
            usingWhiteBox = !config.blackBox,
            enableAdvancedFormats = config.enableAdvancedFormats,
            inferFormatFromNames = config.inferFormatFromNames,
            enableJsonPatchSupport = config.enableJsonPatchSupport,
            enableXmlWithAttributesSupport = config.enableXmlWithAttributesSupport,
            enableMultipartFormDataSupport = config.enableMultipartFormDataSupport,
        )

        init {
            if(probUseDefault !in 0.0..1.0){
                throw IllegalArgumentException("Invalid probUseDefault: $probUseDefault")
            }
            if(probUseExamples !in 0.0..1.0){
                throw IllegalArgumentException("Invalid probUseExamples: $probUseExamples")
            }
        }
    }


    /**
     * clean cache in order to avoid different dto schema with different configurations, eg, enableConstraintHandling.
     */
    fun cleanCache(){
        refCache.clear()
        dtoCache.clear()
    }


    @Deprecated("User other version instead")
    fun addActionsFromSwagger(swagger: OpenAPI,
                              actionCluster: MutableMap<String, Action>,
                              endpointsToSkip: List<Endpoint> = listOf(),
                              doParseDescription: Boolean = false,
                              enableConstraintHandling: Boolean
    ) : List<String> {
        return addActionsFromSwagger(RestSchema(SchemaOpenAPI("",swagger, SchemaLocation.MEMORY)), actionCluster, endpointsToSkip,
            Options(doParseDescription = doParseDescription, enableConstraintHandling = enableConstraintHandling)
        )
    }

    /**
     * Given a parsed OpenAPI schema, create action templates that will be added to the input [actionCluster]/
     *
     * @return list of error/warning messages
     */
    fun addActionsFromSwagger(schemaHolder: RestSchema,
                              actionCluster: MutableMap<String, Action>,
                              endpointsToSkip: List<Endpoint> = listOf(),
                              options: Options
    ) : List<String> {

        actionCluster.clear()
        cleanCache()

        val messages = mutableListOf<String>()
        val skipped = mutableListOf<Endpoint>()
        val errorEndpoints = mutableListOf<String>()

        val swagger = schemaHolder.main.schemaParsed

        swagger.paths
            .forEach { e ->
                handlePathItem(
                    e.key,
                    e.value,
                    messages,
                    endpointsToSkip,
                    skipped,
                    actionCluster,
                    schemaHolder,
                    options,
                    errorEndpoints
                )
            }

        ActionBuilderUtil.verifySkipped(skipped,endpointsToSkip)
        ActionBuilderUtil.printActionNumberInfo("RESTful API", actionCluster.size, skipped.size, errorEndpoints.size)

        return messages
    }

    private fun handlePathItem(
        pathKey: String,
        pathItem: PathItem,
        messages: MutableList<String>,
        endpointsToSkip: List<Endpoint>,
        skipped: MutableList<Endpoint>,
        actionCluster: MutableMap<String, Action>,
        schemaHolder: RestSchema,
        options: Options,
        errorEndpoints: MutableList<String>
    ) {
        val swagger = schemaHolder.main.schemaParsed
        val basePath = getBasePathFromURL(swagger)

        /*
           In V2 there that a "host" and "basePath".
           In V3, this was replaced by a "servers" list of URLs.
           The "paths" are then appended to such URLs, which works
           like a "host+basePath"
         */
        val restPath = RestPath(if (basePath == "/") pathKey else (basePath + pathKey))

        //filtering is based on raw path declaration, without base
        //TODO might want to support both cases in the future
        val rawPath = RestPath(pathKey)

        if (pathItem.`$ref` != null) {
            val pi = SchemaUtils.getReferencePathItem(schemaHolder,schemaHolder.main,pathItem.`$ref`,messages)
                ?: return
            handlePathItem(pathKey, pi, messages,endpointsToSkip,skipped,actionCluster,schemaHolder,options,errorEndpoints)
            return
        }

        if (pathItem.parameters != null && pathItem.parameters.isNotEmpty()) {
            /*
              TODO this is for parameters that apply to all endpoints for given path
             */
            messages.add("Currently cannot handle 'path-scope' parameters in $pathKey")
        }

        if (!pathItem.description.isNullOrBlank()) {
            //TODO should we do something with it for doParseDescription?
        }

        val h = { verb: HttpVerb, operation: Operation ->
            if (endpointsToSkip.any { it.verb == verb && it.path.isEquivalent(rawPath) }) {
                skipped.add(Endpoint(verb, restPath))
            } else {
                handleOperation(
                    actionCluster,
                    verb,
                    restPath,
                    operation,
                    schemaHolder,
                    schemaHolder.main,
                    options,
                    errorEndpoints,
                    messages
                )
            }
        }

        if (pathItem.get != null) h(HttpVerb.GET, pathItem.get)
        if (pathItem.post != null) h(HttpVerb.POST, pathItem.post)
        if (pathItem.put != null) h(HttpVerb.PUT, pathItem.put)
        if (pathItem.patch != null) h(HttpVerb.PATCH, pathItem.patch)
        if (pathItem.options != null) h(HttpVerb.OPTIONS, pathItem.options)
        if (pathItem.delete != null) h(HttpVerb.DELETE, pathItem.delete)
        if (pathItem.trace != null) h(HttpVerb.TRACE, pathItem.trace)
        if (pathItem.head != null) h(HttpVerb.HEAD, pathItem.head)
    }

    /**
     * Creates a Gene object for Data Transfer Objects (DTOs) based on the provided parameters.
     *
     * @param dtoSchemaName The name of the DTO schema to create a Gene for.
     * @param allSchemas The string containing all DTO schemas, including the one specified by 'dtoSchemaName'.
     *      The expected format is "name: { "type name": "schema", "ref name": "schema", .... }"
     * @param options The options to customize the gene creation process.
     * @return A Gene object representing the specified DTO schema.
     * @throws IllegalArgumentException if the provided 'name' is not found at the beginning of 'allSchemas'.
     * @throws IllegalStateException if the schema with the specified 'name' cannot be found in 'allSchemas'.
     *
     * @param examples values to offer for the wanted schema as a whole, each with an optional
     *                 name, beside the genes derived from it. They take the same path as a REST
     *                 parameter's examples, so they never go through the OpenAPI parser, and as
     *                 for those, none is offered unless [Options.probUseExamples] gives it a chance.
     * @see Gene
     * @see Options
     */
    fun createGeneForDTO(dtoSchemaName: String,
                         allSchemas: String,
                         options: Options,
                         examples: List<Pair<Any,String?>> = listOf()
    ) : Gene{
        if(!allSchemas.startsWith("\"$dtoSchemaName\"")){
            throw IllegalArgumentException("Invalid name $dtoSchemaName for schema $allSchemas")
        }

        val allSchemasValue = allSchemas.substring(1 + dtoSchemaName.length + 2)

        val schemas = getMapStringFromSchemas(allSchemasValue)
        val dtoSchema = schemas[dtoSchemaName] ?: throw IllegalStateException("cannot find the schema with $dtoSchemaName from $allSchemas")

        //gated here rather than left to the assembler, which would wrap them in a choice weighted at zero
        val offered = if (options.probUseExamples > 0) examples else listOf()

        /*
            The cache is keyed on the schema text alone, so it can only serve a call that brings
            no examples: two callers may share a schema and still offer different examples for it.
         */
        if(offered.isEmpty() && dtoCache.containsKey(dtoSchema)){
            return dtoCache[dtoSchema]!!.copy()
        }

        //FIXME here we are swallowing all error messages in schema
        //FIXME duplicated code
        val (currentSchema, schemaHolder) = buildOpenApiSchema(mapper.readTree(allSchemasValue), "3.0.0")
        val swagger = currentSchema.schemaParsed

        var wanted: Gene? = null

        schemas.forEach { (t, u) ->
            val forThisOne = if (t == dtoSchemaName) offered else listOf()
            val gene = getGene(t,
                swagger.components.schemas[t]!!,
                schemaHolder,
                currentSchema,
                ArrayDeque(),
                t,
                options,
                examples = forThisOne,
                messages = mutableListOf())
            if (forThisOne.isEmpty()) {
                dtoCache[u] = gene
            }
            if (t == dtoSchemaName) {
                wanted = gene
            }
        }

        return (wanted ?: throw IllegalStateException("No gene was built for $dtoSchemaName")).copy()
    }

    /**
     * create gene based on dto schema
     *
     * @param name the name of gene
     * @param dtoSchema the schema of dto
     * @param referenceTypeName the name (eg, class name) of the reference type
     */
    fun createGeneForDTO(name: String,
                         dtoSchema: String,
                         referenceTypeName: String?,
                         options: Options
    ) : Gene{

        if(! dtoSchema.startsWith("\"$name\"")){
            throw IllegalArgumentException("Invalid name $name for schema $dtoSchema")
        }

        if(dtoCache.containsKey(dtoSchema)){
            return dtoCache[dtoSchema]!!.copy()
        }

        //Note to simplify code, we just create a whole OpenAPI schema
        val parsedDtoSchema = mapper.readTree("{$dtoSchema}")
        val schemaNode = parsedDtoSchema.get(name)
            ?: throw IllegalArgumentException("Schema '$name' not found in dto schema")
        val schemas = mapper.createObjectNode()
        schemas.set<JsonNode>(name, schemaNode)

        //FIXME here we are swallowing all error messages in schema
        //FIXME duplicated code
        val (currentSchema, schemaHolder) = buildOpenApiSchema(schemas, "3.0.0")
        val gene = createObjectGene(
            name,
            currentSchema.schemaParsed.components.schemas[name]!!,
            schemaHolder,
            currentSchema,
            ArrayDeque(),
            referenceTypeName,
            options,
            listOf(),
            mutableListOf())
        dtoCache[dtoSchema] = gene
        return gene.copy()
    }

    fun createGenesForDTOs(names: List<String>,
                           dtoSchemas: List<String>,
                           referenceTypeNames: List<String?>,
                           options: Options
    ) : List<Gene>{

        Lazy.assert { names.size == dtoSchemas.size }

        dtoSchemas.forEachIndexed { index, s ->
            if(! s.startsWith("\"${names[index]}\"")){
                throw IllegalArgumentException("Invalid name ${names[index]} for schema $s")
            }
        }


        val unidentified = dtoSchemas.mapIndexed { index, s -> index to s  }.filter{ !dtoCache.containsKey(it.second) }

        //Note to simplify code, we just create a whole OpenAPI schema
        val schema = """
            {
                "openapi": "3.0.0",
                "$OPENAPI_COMPONENT_NAME": {
                    "$OPENAPI_SCHEMA_NAME": {
                        ${unidentified.joinToString(",") { it.second }}
                    }
                }
            }          
        """.trimIndent()

        //FIXME here we are swallowing all error messages in schema
        //FIXME duplicated code
        val swagger = OpenAPIParser().readContents(schema,null,null)
        val currentSchema = SchemaOpenAPI(schema,swagger.openAPI, SchemaLocation.MEMORY)
        val schemaHolder = RestSchema(currentSchema)

        unidentified.forEach {s->
            val gene = getGene(names[s.first],
                swagger.openAPI.components.schemas[names[s.first]]!!,schemaHolder, currentSchema,
                ArrayDeque(), referenceTypeNames[s.first], options, messages = mutableListOf())
            if (!dtoCache.containsKey(s.second))
                dtoCache[s.second] = gene
        }

        return dtoSchemas.map { dtoCache[it]!!.copy() }
    }

    /**
     * Create a Gene from a set of related JSON-Schema definitions supplied as already-parsed
     * [JsonNode]s.
     *
     * @param rootName the key in [schemasByName] whose gene is returned
     * @param schemasByName every schema to register, keyed by component name; must contain [rootName]
     * @param options the options to customize the gene creation process
     * @return the Gene for [rootName]
     * @throws IllegalArgumentException if [rootName] is not present in [schemasByName]
     */
    fun createGeneForDTO(
        rootName: String,
        schemasByName: Map<String, JsonNode>,
        options: Options
    ): Gene {

        if (!schemasByName.containsKey(rootName)) {
            throw IllegalArgumentException("Root schema '$rootName' not present among provided schemas")
        }

        val schemas = mapper.createObjectNode()
        schemasByName.forEach { (name, node) -> schemas.set<JsonNode>(name, node) }
        val (currentSchema, schemaHolder) = buildOpenApiSchema(schemas, "3.1.0")
        val parsed = currentSchema.schemaParsed

        val schema = parsed.components.schemas[rootName]
            ?: throw IllegalStateException("Cannot find schema '$rootName' after parsing")

        return getGene(
            rootName,
            schema,
            schemaHolder,
            currentSchema,
            ArrayDeque(),
            rootName,
            options,
            messages = mutableListOf()
        ).copy()
    }


    private fun resolveResponse(
        schema: RestSchema,
        currentSchema: SchemaOpenAPI,
        responseOrRef: ApiResponse,
        messages: MutableList<String>
    ): ApiResponse? {

        val sref = responseOrRef.`$ref`
            ?: return responseOrRef

        return SchemaUtils.getReferenceResponse(schema,currentSchema,sref, messages)
    }

    private fun handleOperation(
        actionCluster: MutableMap<String, Action>,
        verb: HttpVerb,
        restPath: RestPath,
        operation: Operation,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        options: Options,
        errorEndpoints: MutableList<String>,
        messages: MutableList<String>
    ) {

        try{
            val params = extractParams(verb, restPath, operation, schemaHolder,currentSchema, options, messages)
            repairParams(params, restPath, messages)

            val produces = operation.responses?.values //different response objects based on HTTP code
                ?.asSequence()
                ?.mapNotNull { resolveResponse(schemaHolder,currentSchema, it,messages) }
                ?.filter { it.content != null && it.content.isNotEmpty() }
                //each response can have different media-types
                ?.flatMap { it.content.keys }
                ?.toSet() // remove duplicates
                ?.toList()
                ?: listOf()

            val actionId = "$verb$restPath"
            val links = operation.responses
                ?.filter { it.value.links != null && it.value.links.isNotEmpty() }
                ?.flatMap { res ->  res.value.links.map {
                    Triple(
                        res.key, // the status code, used as key to identify the response object
                        it.key,  // the name of the link
                        it.value) // the actual link definition
                }
                }
                ?.mapNotNull {
                    try {
                        val ref = it.third.`$ref`
                        val link = if (ref.isNullOrBlank()) {
                            it.third
                        } else {
                            SchemaUtils.getReferenceLink(schemaHolder,currentSchema, ref, messages)
                        }
                        if (link == null) {
                            null
                        } else {
                            RestLink(
                                statusCode = it.first.toInt(),
                                name = it.second,
                                operationId = link.operationId,
                                operationRef = link.operationRef,
                                parameterDefinitions = link.parameters ?: mapOf(),
                                requestBody = link.requestBody?.toString(),
                                server = link.server?.toString()
                            )
                        }
                    }
                    catch (e: Exception){
                        messages.add("Failed to handle link definition ${it.second}: ${e.message}")
                        null
                    }
                } ?: listOf()

            val action = RestCallAction(actionId, verb, restPath, params, produces = produces,
                operationId = operation.operationId, links = links
            )

            if (options.doParseDescription) {
                var info = operation.description
                if (!info.isNullOrBlank() && !info.endsWith(".")) info += "."
                if (!operation.summary.isNullOrBlank()) info = if (info == null) operation.summary else (info + " " + operation.summary)
                if (!info.isNullOrBlank() && !info.endsWith(".")) info += "."
                action.initTokens(info)
            }

            actionCluster[action.getName()] = action
        }catch (e: Exception){
            messages.add("Fail to handle endpoint $verb$restPath due to ${e.message}")
            errorEndpoints.add("$verb$restPath")
        }
    }


    private fun extractParams(
        verb: HttpVerb,
        restPath: RestPath,
        operation: Operation,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        options: Options,
        messages: MutableList<String>
    ): MutableList<Param> {

        val params = mutableListOf<Param>()

        removeDuplicatedParams(schemaHolder,currentSchema,operation,messages)
            .forEach { p ->

                if(p.`$ref` != null){
                    val param = SchemaUtils.getReferenceParameter(schemaHolder,currentSchema, p.`$ref`, messages)
                    if(param == null){
                        messages.add("Failed to handle ${p.`$ref`} in $verb:$restPath")
                    } else {
                        handleParam(param, schemaHolder, currentSchema, params, options, messages)
                    }
                } else {
                    handleParam(p, schemaHolder,currentSchema, params, options, messages)
                }
            }

        handleBodyPayload(operation, verb, restPath, schemaHolder, currentSchema, params, options, messages)

        return params
    }

    private fun exampleObjects(
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        example: Any?,
        examples: Map<String, Example>?,
        messages: MutableList<String>
    ) : List<Pair<Any,String?>>{

        /**
         * List of pairs value/name.
         * the name if optional, as only defined for "examples"
         */
        val data = mutableListOf<Pair<Any, String?>>()

        if(example != null){
            data.add(Pair(example,null))
        }
        if(!examples.isNullOrEmpty()){
            examples.entries.forEach {
                val exm = if(it.value.`$ref` != null){
                    SchemaUtils.getReferenceExample(schemaHolder, currentSchema, it.value.`$ref`, messages)
                } else {
                    it.value
                }
                if(exm != null) {
                    data.add(Pair(exm.value, it.key))
                }
            }
        }
        return data
    }

    private fun handleParam(p: Parameter,
                            schemaHolder: RestSchema,
                            currentSchema: SchemaOpenAPI,
                            params: MutableList<Param>,
                            options: Options,
                            messages: MutableList<String>
    ) {
        val name = p.name ?: "undefined"
        val description = p.description

        if(p.schema == null){
            messages.add("No schema definition for parameter $name")
            return
        }

        val examples = if(options.probUseExamples > 0) {
            exampleObjects(schemaHolder, currentSchema, p.example, p.examples, messages)
        } else {
            listOf()
        }

        var gene = getGene(
            name,
            p.schema,
            schemaHolder,
            currentSchema,
            referenceClassDef = null,
            options = options,
            isInPath = p.`in` == "path",
            examples = examples,
            messages = messages
        )

        if (p.required != true && p.`in` != "path" && gene !is OptionalGene) {
            // As of V3, "path" parameters must be required
            gene = OptionalGene(name, gene)
        }

        // TODO: Adding description to the parameter occurs in multiple places. This can be refactored.
        when (p.`in`) {
            "query" -> params.add(QueryParam(name, gene, p.explode ?: true, p.style ?: Parameter.StyleEnum.FORM)
                .apply { this.description = description })
            /*
                a path is inside a Disruptive Gene, because there are cases in which we want to prevent
                mutation. Note that 1.0 means can always be mutated
             */
            "path" -> params.add(PathParam(name, CustomMutationRateGene(name, gene, 1.0))
                .apply { this.description = description }
            )
            "header" -> params.add(HeaderParam(name, gene).apply { this.description = description })
            "cookie" -> params // do nothing?
            //TODO "cookie" does it need any special treatment? as anyway handled in auth configs
            else -> throw IllegalStateException("Unrecognized: ${p.getIn()}")
        }
    }

    /**
     * Have seen some cases of (old?) Swagger wrongly marking path params as query params
     */
    private fun repairParams(params: MutableList<Param>, restPath: RestPath, messages: MutableList<String>) {

        restPath.getVariableNames().forEach { n ->

            val p = params.find { p -> p is PathParam && p.name == n }
            if (p == null) {
                messages.add("No path parameter for variable '$n' in $restPath")

                //this could happen if bug in Swagger
                var fixed = false
                for (i in 0 until params.size) {
                    if (params[i] is QueryParam && params[i].name == n) {
                        params[i] = PathParam(params[i].name, CustomMutationRateGene(params[i].gene.name, params[i].gene, 1.0))
                        fixed = true
                        break
                    }
                }

                if (!fixed) {
                    //just create a string
                    val k = PathParam(n, CustomMutationRateGene(n, StringGene(n), 1.0))
                    params.add(k)
                }
            }
        }
    }

    private fun handleBodyPayload(
        operation: Operation,
        verb: HttpVerb,
        restPath: RestPath,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        params: MutableList<Param>,
        options: Options,
        messages: MutableList<String>
    ) {

        // Return early if requestBody is missing
        val body = operation.requestBody ?: return

        if (operation.requestBody == null) {
            return
        }

        if (!listOf(HttpVerb.POST, HttpVerb.PATCH, HttpVerb.PUT).contains(verb)) {
            messages.add("Issue in $restPath: in OpenAPI, body payloads are not allowed for $verb," +
                    " although they are technically valid for HTTP (RFC 9110).")
            //https://swagger.io/docs/specification/describing-request-body/
            //https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.1-6
        }

        // Handle dereferencing if requestBody is referenced
        val resolvedBody = if (body.`$ref` != null) {
            SchemaUtils.getReferenceRequestBody(schemaHolder,currentSchema, body.`$ref`, messages) ?: return
        } else {
            body
        }

        val description = operation.description ?: null

        val bodies = resolvedBody.content?.filter {
            /*
                If it is a reference, then it must be present.
                Had issue with SpringFox in Proxyprint generating wrong schemas
                when WebRequest and Principal are used
             */
            if (it.value.schema == null) {
                false
            } else {
                val reference = it.value.schema.`$ref`
                reference.isNullOrBlank()
                        || SchemaUtils.getReferenceSchema(schemaHolder,currentSchema, reference,messages) != null
            }
        } ?: emptyMap()

        if (bodies.isEmpty()) {
            messages.add("No valid body-payload for $verb:$restPath")
            /*
                This will/should be handled by Testability Transformations at runtime.
                So we just default to a string map
             */
            return
        }


        /*
            FIXME as of V3, different types might have different body definitions.
            This should refactored to enable possibility of different BodyParams
        */
        val obj: MediaType = bodies.values.first()
        val examples = if(options.probUseExamples > 0) {
            exampleObjects(schemaHolder, currentSchema, obj.example, obj.examples, messages)
        } else {
            listOf()
        }

        val isJsonPatch = options.enableJsonPatchSupport &&
                verb == HttpVerb.PATCH && bodies.keys.any { it.contains("json-patch", ignoreCase = true) }

        /*
            Parts are computed also when multipart is not declared, as it is a fallback if declared types get a 415.
            Eg, a file upload declared as JSON or any type, with `format: binary` properties.
         */
        val multipart = if (options.enableMultipartFormDataSupport) {
            resolveMultipartSchema(bodies, schemaHolder, currentSchema, messages)
                ?: resolveObjectSchema(obj, schemaHolder, currentSchema, messages)
        } else null
        val multipartParts = multipart?.let { extractMultipartParts(it.first, it.second, messages) } ?: mapOf()
        val isMultipartDeclared = bodies.keys.any { HttpWsUtil.isContentTypeMultipartForm(it) }

        val name: String
        var gene: Gene
        if (isJsonPatch) {
            /*
                The body is a JSON Patch document (RFC 6902), not a regular object, so it is not built
                from the media type schema. resolveResourceSchema returns the OpenAPI Schema of the resource
                being patched, found by inspecting sibling operations on the same path (GET 2xx response,
                else PUT/POST requestBody). We turn that schema into a gene via getGene so the patch
                operations reference real fields/paths of the resource, and use it to seed the
                JsonPatchDocumentGene. If no resource schema is found, the gene is still built with
                resourceGene == null and emits generic, structurally valid operations.
            */
            name = "body"
            val patchResourceSchema = JsonPatchSchemaResolver.resolveResourceSchema(
                operation,
                schemaHolder,
                currentSchema,
                messages
            )
            val resourceGene = patchResourceSchema?.let {
                getGene(name, it, schemaHolder, currentSchema, referenceClassDef = null, options = options, messages = messages)
            }
            gene = JsonPatchDocumentGene(name, resourceGene)
        } else {
            if (options.enableXmlWithAttributesSupport) {
                // $ref schemas do not carry XML metadata; resolving the reference is required to obtain the correct XML element name from the target schema
                val deref = obj.schema.`$ref`?.let { ref -> SchemaUtils.getReferenceSchema(schemaHolder, currentSchema, ref, messages) } ?: obj.schema
                name = deref?.xml?.name ?: deref?.`$ref`?.substringAfterLast("/") ?: "body"
            } else {
                // Pre-feature behaviour: the body gene was unconditionally named "body"
                name = "body"
            }
            val useMultipartGene = multipart != null && multipartParts.isNotEmpty()
                    && (isMultipartDeclared || multipartParts.values.any { it.isFile })
            gene = if (useMultipartGene) {
                //each part built directly, file parts with the minimal files of their type
                createMultipartGene(name, multipart!!.second, multipartParts, schemaHolder, currentSchema, options, messages)
            } else {
                getGene(name, obj.schema, schemaHolder, currentSchema, referenceClassDef = null, options = options, messages = messages, examples = examples)
            }
        }

        if (resolvedBody.required != true && gene !is OptionalGene) {
            gene = OptionalGene(name, gene)
        }

        val contentTypeGene = EnumGene<String>(RestGeneSpecialNames.CONTENT_TYPE.name, bodies.keys)

        val bodyParam = BodyParam(gene, contentTypeGene, parts = multipartParts, withFallbackContentTypes = !isJsonPatch)
            .apply { this.description = description }

        val ns = bodyParam.notSupportedContentTypes
        if(ns.isNotEmpty()){
            messages.add("Not supported content types for body payload in $verb:$restPath : ${ns.joinToString()}." +
                    " It will be treated as TEXT.")
        }

        params.add(bodyParam)
    }

    /**
     * The multipart/form-data media type of the body, with its schema ($ref resolved), if any
     */
    private fun resolveMultipartSchema(
        bodies: Map<String, MediaType>,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        messages: MutableList<String>
    ): Pair<MediaType, Schema<*>>? {
        val multipart = bodies.entries.find { HttpWsUtil.isContentTypeMultipartForm(it.key) }?.value ?: return null
        return resolveSchema(multipart, schemaHolder, currentSchema, messages)
    }

    /**
     * The given media type with its schema ($ref resolved), if it is an object with properties
     */
    private fun resolveObjectSchema(
        mediaType: MediaType,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        messages: MutableList<String>
    ): Pair<MediaType, Schema<*>>? =
        resolveSchema(mediaType, schemaHolder, currentSchema, messages)
            ?.takeIf { !it.second.properties.isNullOrEmpty() }

    private fun resolveSchema(
        mediaType: MediaType,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        messages: MutableList<String>
    ): Pair<MediaType, Schema<*>>? {
        val rawSchema = mediaType.schema ?: return null
        val ref = rawSchema.`$ref`
        val schema = if (ref == null) rawSchema
            else SchemaUtils.getReferenceSchema(schemaHolder, currentSchema, ref, messages) ?: return null
        return Pair(mediaType, schema)
    }

    /**
     * In multipart/form-data, each property of the schema is a part.
     * For each one, extract whether it is a file (`format: binary`) and its declared `encoding` content type.
     */
    private fun extractMultipartParts(
        multipart: MediaType,
        schema: Schema<*>,
        messages: MutableList<String>
    ): Map<String, PartMeta> {

        val properties = schema.properties
        if (properties.isNullOrEmpty()) {
            messages.add("A multipart/form-data body has no properties in its schema, so it has no parts.")
            return mapOf()
        }

        return properties.entries.associate { (name, propertySchema) ->
            //both the encoding entry and its contentType are optional in OpenAPI
            val encoding = multipart.encoding?.get(name)
            val declared = encoding?.contentType?.let { contentTypes(it) } ?: listOf()
            //for arrays, `format: binary` is on the items
            val isFile = propertySchema?.format.equals("binary", ignoreCase = true)
                    || propertySchema?.items?.format.equals("binary", ignoreCase = true)
            name to PartMeta(isFile = isFile, declaredContentTypes = declared)
        }
    }

    /**
     * Object with one field per part. A file part always gets a minimal valid file of its `encoding` content type
     * (any type if none is declared), which passes content checks (eg magic bytes), instead of a random string.
     * Text types (eg CSV) and non-file parts are built as usual.
     */
    private fun createMultipartGene(
        name: String,
        schema: Schema<*>,
        parts: Map<String, PartMeta>,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        options: Options,
        messages: MutableList<String>
    ): Gene {
        val fields = schema.properties.map { (partName, partSchema) ->
            val files = parts[partName]?.takeIf { it.isFile }?.let { MinimalFiles.forContentTypes(it.declaredContentTypes) }
            val gene = if (files.isNullOrEmpty()) {
                getGene(partName, partSchema, schemaHolder, currentSchema, referenceClassDef = null, options = options, messages = messages)
            } else {
                //not nullable, as multipart has no null: a part is either sent or not (optional)
                fileGene(partName, partSchema, files, options)
            }
            possiblyOptional(gene, schema.required?.contains(partName))
        }
        return ObjectGene(name, fields)
    }

    //for arrays, `format: binary` is on the items
    private fun fileGene(name: String, schema: Schema<*>, files: List<String>, options: Options): Gene =
        if (schema.items == null) EnumGene(name, files)
        else ArrayGene(
            name,
            template = EnumGene(name, files),
            minSize = if (options.enableConstraintHandling) schema.minItems else null,
            maxSize = if (options.enableConstraintHandling) schema.maxItems else null
        )

    //encoding contentType can be a comma-separated list
    private fun contentTypes(contentType: String): List<String> =
        contentType.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    private fun possiblyOptional(gene: Gene, required: Boolean?): Gene {
        if (required != true) {
            return OptionalGene(gene.name, gene).also { GeneUtils.preventCycles(it) }
        }
        return gene
    }

    private fun possiblyNullable(gene: Gene, nullable: Boolean) : Gene{
        if(nullable) {
            return NullableGene(gene.name, gene).also { GeneUtils.preventCycles(it) }
        }
        return gene
    }

    private fun getGene(
        name: String,
        schema: Schema<*>,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        history: Deque<String> = ArrayDeque(),
        referenceClassDef: String?,
        options: Options,
        isInPath: Boolean = false,
        examples: List<Pair<Any,String?>> = listOf(),
        messages: MutableList<String>
    ): Gene {

        if (!schema.`$ref`.isNullOrBlank()) {
            return createObjectFromReference(name, schema.`$ref`, schemaHolder,currentSchema, history, options, examples, messages)
        }

        /*
            Nullability is different between 3.0.0 and 3.1.0.
            Also, it makes sense ONLY for body payloads... as it is not possible to express null values
            in a URL (eg query and path), as those have ambiguous interpretation, eg,
            something like /api?x or /api?x= would in most cases treated as an empty string "".
         */
        val nullable_3_0 = (schema.nullable != null && schema.nullable)
        val nullable_3_1 = schema.types?.contains("null") ?: false
        val nullable = nullable_3_0 || nullable_3_1

        val gene = getNonNullGene(
            schema,
            name,
            options,
            messages,
            isInPath,
            examples,
            schemaHolder,
            currentSchema,
            history,
            referenceClassDef
        )

        return possiblyNullable(gene, nullable)
    }

    private fun getNonNullGene(
        schema: Schema<*>,
        name: String,
        options: Options,
        messages: MutableList<String>,
        isInPath: Boolean,
        examples: List<Pair<Any, String?>>,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        history: Deque<String>,
        referenceClassDef: String?
    ): Gene {
        /*
            https://github.com/OAI/OpenAPI-Specification/blob/3.0.1/versions/3.0.1.md#dataTypeFormat

        Common Name	    type	format	Comments
        integer	        integer	int32	signed 32 bits
        long	        integer	int64	signed 64 bits
        float	        number	float
        double	        number	double
        string	        string
        byte	        string	byte	base64 encoded characters
        binary	        string	binary	any sequence of octets
        boolean	        boolean
        date	        string	date	As defined by full-date - RFC3339
        dateTime	    string	date-time	As defined by date-time - RFC3339
        password	    string	password	Used to hint UIs the input needs to be obscured.
         */


        val type = schema.type ?: schema.types?.firstOrNull { it != "null" }
        val format = schema.format

        if (schema.enum?.isNotEmpty() == true) {

            when (type) {
                "string" -> {
                    return EnumGene(name, (schema.enum.map {
                        if (it !is String)
                            LoggingUtil.uniqueWarn(
                                log,
                                "an item of enum is not string (ie, ${it::class.java.simpleName}) for a property whose `type` is string and `name` is $name"
                            )
                        it.toString()
                    } as MutableList<String>).apply {
                        if (options.invalidData) {
                            //Besides the defined values, add one to test robustness
                            add("EVOMASTER")
                        }
                    })
                        .apply { this.description = schema.description }
                }
                /*
                    Looks like a possible bug in the parser, where numeric enums can be read as strings... got this
                    issue in GitLab schemas, eg for visibility_level
                 */
                "integer" -> {
                    if (format == "int64") {
                        val data: MutableList<Long> = schema.enum
                            .map { if (it is String) it.toLong() else it as Long }
                            .toMutableList()

                        return EnumGene(name, (data).apply { add(42L) })
                    }

                    val data: MutableList<Int> = schema.enum
                        .map { if (it is String) it.toInt() else it as Int }
                        .toMutableList()
                    return EnumGene(name, data.apply { add(42) })
                }

                "number" -> {
                    //if (format == "double" || format == "float") {
                    //TODO: Is it always casted as Double even for Float??? Need test
                    val data: MutableList<Double> = schema.enum
                        .map { if (it is String) it.toDouble() else it as Double }
                        .toMutableList()
                    return EnumGene(name, data.apply { add(42.0) })
                }

                else -> messages.add("Cannot handle enum of type: $type")
            }
        }


        //first check for "optional" format
        when (format?.lowercase()) {
            "char" -> return buildStringGeneForChar(name, isInPath)
            "int8", "int16", "int32" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                IntegerGene::class.java,
                options,
                null,
                isInPath,
                examples,
                format,
                messages
            )//IntegerGene(name)
            "int64" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                LongGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            ) //LongGene(name)
            "double" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                DoubleGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//DoubleGene(name)
            "float" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                FloatGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//FloatGene(name)
            "password" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                StringGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//StringGene(name) //nothing special to do, it is just a hint
            "binary" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                StringGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//StringGene(name) //does it need to be treated specially?
            "byte" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                Base64StringGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//Base64StringGene(name)
            "date", "local-date" -> return DateGene(name, onlyValidDates = !options.invalidData)
            "date-time", "local-date-time" -> {
                val f = if (format.lowercase() == "date-time") {
                    FormatForDatesAndTimes.RFC3339
                } else {
                    FormatForDatesAndTimes.ISO_LOCAL
                }
                return DateTimeGene(
                    name,
                    format = f,
                    date = DateGene("date", onlyValidDates = !options.invalidData, format = f),
                    time = TimeGene("time", onlyValidTimes = !options.invalidData, format = f)
                )
            }

            else -> if (format != null) {

                if(options.enableAdvancedFormats){
                    val advanced = createGeneBasedOnAdvancedFormats(format,schema,name, options, messages, isInPath, examples, schemaHolder, currentSchema, history, referenceClassDef)
                    if(advanced != null) {
                        return advanced
                    }
                }
                messages.add("Unhandled format '$format' for '$name'")
            }
        }

        /*
                If a format is not defined, the type should default to
                the JSON Schema definition
         */
        when (type?.lowercase()) {
            "integer" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                IntegerGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )
            "number" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                DoubleGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )//DoubleGene(name)
            "boolean" -> return BooleanGene(name)
            "string" -> {
                return if (schema.pattern == null) {
                    val gene = createNonObjectGeneWithSchemaConstraints(
                        schema,
                        name,
                        StringGene::class.java,
                        options,
                        null,
                        isInPath,
                        examples,
                        messages = messages
                    ) //StringGene(name)

                    if(options.inferFormatFromNames){
                        heuristicInferFormatFromName(gene, name, schema.description)
                    } else {
                        gene
                    }
                } else {
                    // this fallbacks to StringGene if RegexGene creation fails, handling exceptions and logging
                    createNonObjectGeneWithSchemaConstraints(
                        schema,
                        name,
                        RegexGene::class.java,
                        options,
                        null,
                        isInPath,
                        examples,
                        messages = messages
                    )
                }
            }

            "array" -> {
                if (schema is ArraySchema || schema is JsonSchema) {

                    val arrayType: Schema<*> = if (schema.items == null) {
                        LoggingUtil.uniqueWarn(
                            log, "Array type '$name' is missing mandatory field 'items' to define its type." +
                                    " Defaulting to 'string'"
                        )
                        Schema<Any>().also { it.type = "string" }
                    } else {
                        schema.items
                    }

                    // Use the XML name from schema.xml.name (the name of the array element in XML)
                    // if available, otherwise fallback to name + "_item".
                    // When XML support is disabled, ignore xml.name and always use the generic
                    // fallback, so we emulate the pre-XML-support behaviour of EvoMaster.
                    val itemName = if (options.enableXmlWithAttributesSupport) {
                        schema.xml?.name ?: (name + "_item")
                    } else {
                        name + "_item"
                    }
                    val template = getGene(
                        itemName,
                        arrayType,
                        schemaHolder,
                        currentSchema,
                        history,
                        referenceClassDef = null,
                        options = options,
                        messages = messages
                    )//Could still have an empty []
                    //if (template is CycleObjectGene) {
                    //return CycleObjectGene("<array> ${template.name}")
                    //}
                    return createNonObjectGeneWithSchemaConstraints(
                        schema,
                        name,
                        ArrayGene::class.java,
                        options,
                        template,
                        isInPath,
                        examples,
                        messages = messages
                    )//ArrayGene(name, template)
                } else {
                    LoggingUtil.uniqueWarn(log, "Invalid 'array' definition for '$name'")
                }
            }

            "object" -> {
                val properties = schema.properties ?: emptyMap()

                // Only detect XML attribute fields when XML support is enabled. When disabled,
                // this stays empty so we fall back to a plain ObjectGene (attributes rendered as
                // child elements), matching how EvoMaster behaved before ObjectWithAttributesGene.
                val attributeNames = if (options.enableXmlWithAttributesSupport) {
                    properties
                        .filterValues { it.xml?.attribute == true }
                        .keys
                } else {
                    emptySet()
                }

                if (attributeNames.isNotEmpty()) {
                    val fields = properties.map { (propName, propSchema) ->
                        getGene(
                            propName,
                            propSchema,
                            schemaHolder,
                            currentSchema,
                            history,
                            referenceClassDef,
                            options,
                            false,
                            examples,
                            messages
                        )
                    }

                    return ObjectWithAttributesGene(
                        name = schema.xml?.name ?: name,
                        fixedFields = fields,
                        refType = referenceClassDef,
                        isFixed = true,
                        template = null,
                        additionalFields = null,
                        attributeNames = attributeNames
                    )
                } else {
                    return createObjectGene(
                        name,
                        schema,
                        schemaHolder,
                        currentSchema,
                        history,
                        referenceClassDef,
                        options,
                        examples,
                        messages
                    )
                }
            }
            //TODO file is a hack. I want to find a more elegant way of dealing with it (BMR)
            //FIXME is this even a standard type???
            "file" -> return createNonObjectGeneWithSchemaConstraints(
                schema,
                name,
                StringGene::class.java,
                options,
                null,
                isInPath,
                examples,
                messages = messages
            )
        }

        if ((name == "body" || referenceClassDef != null) && schema.properties?.isNotEmpty() == true) {
            /*
                name == "body": This could happen when parsing a body-payload as formData
                referenceClassDef != null : this could happen when parsing a reference of a constraint (eg, anyOf) of the additionalProperties
            */
            return createObjectGene(
                name,
                schema,
                schemaHolder,
                currentSchema,
                history,
                referenceClassDef,
                options,
                examples,
                messages
            )
        }

        if (type == null && format == null) {
            return createGeneWithUnderSpecificTypeAndSchemaConstraints(
                schema, name, schemaHolder, currentSchema, history, referenceClassDef,
                options, null, isInPath, examples, messages
            )
            //createNonObjectGeneWithSchemaConstraints(schema, name, StringGene::class.java, enableConstraintHandling) //StringGene(name)
        }

        throw IllegalArgumentException("Cannot handle combination $type/$format")
    }

    private fun heuristicInferFormatFromName(
        gene: Gene,
        name: String,
        description: String?
    ): Gene {

        //TODO should handle min/max length constraint, if any

        //RFC 3339, RFC-3339, RFC3339
        //ISO 8601, ISO-8601, ISO8601
        val rfc3339 = description!=null && description.contains("rfc",true) && description.contains("3339",true)
        val iso8601 = description!=null && description.contains("iso",true) && description.contains("8601",true)

        handleNameMatch("uuid",name,gene){n -> UUIDGene(n)}?.let { return it }
        handleNameMatch("email",name,gene){n -> createEmailGene(n)}?.let { return it }
        handleNameMatch("uri", name, gene){n -> UriGene(n) }?.let { return it }
        handleNameMatch("url", name, gene){n -> UrlHttpGene(n) }?.let { return it }
        handleNameMatch("website", name, gene){n -> UrlHttpGene(n) }?.let { return it }
        handleNameMatch("href", name, gene){n -> UrlHttpGene(n) }?.let { return it }
        handleNameMatch("date", name, gene){n ->
            if(rfc3339) {
                DateTimeGene(n, format = FormatForDatesAndTimes.RFC3339)
            } else if(iso8601){
                DateTimeGene(n, format = FormatForDatesAndTimes.ISO_LOCAL)
            } else {
                DateGene(n)
            }
        }?.let { return it }

        if(description == null){
            //nothing we can infer further
            return gene
        }

        //if no name match, look at description, if any
        return when{
            rfc3339 ->  handleDescriptionMatch(name,gene){DateTimeGene(name, format = FormatForDatesAndTimes.RFC3339)}
            iso8601 ->  handleDescriptionMatch(name,gene){DateTimeGene(name, format = FormatForDatesAndTimes.ISO_LOCAL)}
            StringUtils.hasWord(description,"uuid") -> handleDescriptionMatch(name,gene){n -> UUIDGene(n) }
            StringUtils.hasWord(description,"date") -> handleDescriptionMatch(name,gene){n -> DateGene(n) }
            StringUtils.hasWord(description,"uri") -> handleDescriptionMatch(name,gene){n -> UriGene(n)}
            StringUtils.hasWord(description,"url") -> handleDescriptionMatch(name,gene){n -> UrlHttpGene(n) }
            StringUtils.hasWord(description,"urls") -> handleDescriptionMatch(name,gene){n -> UrlHttpGene(n) }
            StringUtils.hasWord(description,"website") -> handleDescriptionMatch(name,gene){n -> UrlHttpGene(n) }
            StringUtils.hasWord(description,"href") -> handleDescriptionMatch(name,gene){n -> UrlHttpGene(n) }
            StringUtils.hasWord(description,"email") -> handleDescriptionMatch(name,gene){n ->  createEmailGene(n)}
            else -> gene
        }
    }

    private fun handleDescriptionMatch(
        name: String,
        gene: Gene,
        producer: (String) -> Gene): Gene {

        val pDescriptionMatch = 0.5

        return ChoiceGene(name, listOf(producer(name), gene), probabilities = listOf(pDescriptionMatch, 1-pDescriptionMatch))
    }

    private fun handleNameMatch(format: String, name: String, gene: Gene, producer: (String) -> Gene) : Gene?{

        val pNameMatch = 0.8

        if(name.startsWith(format,true) || name.endsWith(format, true)) {
            val choice = ChoiceGene(name, listOf(producer(name),gene), probabilities = listOf(pNameMatch,1.0-pNameMatch))
            return choice
        }

        return null
    }

    private fun createGeneBasedOnAdvancedFormats(
        format: String,
        schema: Schema<*>,
        name: String,
        options: Options,
        messages: MutableList<String>,
        isInPath: Boolean,
        examples: List<Pair<Any, String?>>,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        history: Deque<String>,
        referenceClassDef: String?
    ) : Gene? {

        /*
        https://spec.openapis.org/registry/format/

        The (YES) are new, whereas (NO) are already supported since 3.0

        Value 	Description 	JSON Data Type 	Source 	Deprecated
        (YES) base64url 	Binary data encoded as a url-safe string as defined in RFC4648 	string 	  	Yes
        (NO)  binary 	any sequence of octets 	string 	OAS 	Yes
        (NO)  byte 	base64 encoded data as defined in RFC4648 	string 	OAS 	Yes
        (YES) char 	A single character 	string 	  	No
        (YES) commonmark 	commonmark-formatted text 	string 	OAS 	No
        (YES) date-time-local 	RFC3339 date-time without the timezone component 	string 	RFC 3339 	No
        (NO)  date-time 	date and time as defined by date-time - RFC3339 	string 	JSON Schema 	No
        (NO)  date 	date as defined by full-date - RFC3339 	string 	JSON Schema 	No
        (YES) decimal 	A fixed point decimal number of unspecified precision and range 	string, number 	  	No
        (YES) decimal128 	A decimal floating-point number with 34 significant decimal digits 	string, number 	  	No
        (YES) double-int 	an integer that can be stored in an IEEE 754 double-precision number without loss of precision 	number 	  	No
        (NO)  double 	double precision floating point number 	number 	OAS 	No
        (YES) duration 	duration as defined by duration - RFC3339 	string 	JSON Schema 	No
        (YES) email 	An email address as defined as Mailbox in RFC5321 	string 	JSON Schema 	No
        (NO)  float 	single precision floating point number 	number 	OAS 	No
        (YES) hostname 	A host name as defined by RFC1123 	string 	JSON Schema 	No
        (YES) html 	HTML-formatted text 	string 	OAS 	No
        (YES) http-date 	date and time as defined by HTTP-date - RFC7231 	string 	  	No
        (YES) idn-email 	An email address as defined as Mailbox in RFC6531 	string 	JSON Schema 	No
        (YES) idn-hostname 	An internationalized host name as defined by RFC5890 	string 	JSON Schema 	No
        (YES) int16 	signed 16-bit integer 	number 	  	No
        (NO)  int32 	signed 32-bit integer 	number 	OAS 	No
        (NO)  int64 	signed 64-bit integer 	number, string 	OAS 	No
        (YES) int8 	signed 8-bit integer 	number 	OAS 	No
        (YES) ipv4 	An IPv4 address as defined as dotted-quad by RFC2673 	string 	JSON Schema 	No
        (YES) ipv6 	An IPv6 address as defined by RFC4673 	string 	JSON Schema 	No
        (YES) iri-reference 	A Internationalized Resource Identifier as defined in RFC3987 	string 	JSON Schema 	No
        (YES) iri 	A Internationalized Resource Identifier as defined in RFC3987 	string 	JSON Schema 	No
        (YES) json-pointer 	A JSON string representation of a JSON Pointer as defined in RFC6901 	string 	JSON Schema 	No
        (YES) media-range 	A media type as defined by the media-range ABNF production in RFC9110. 	string 	OpenAPI 	No
        (NO)  password 	a string that hints to obscure the value. 	string 	OAS 	No
        (YES) regex 	A regular expression as defined in ECMA-262 	string 	JSON Schema 	No
        (YES) relative-json-pointer 	A JSON string representation of a relative JSON Pointer as defined in draft RFC 01 	string 	JSON Schema 	No
        (YES) sf-binary 	structured fields byte sequence as defined in [RFC8941] 	string 	RFC 8941 	No
        (YES) sf-boolean 	structured fields boolean as defined in [RFC8941] 	string 	RFC 8941 	No
        (YES) sf-decimal 	structured fields decimal as defined in [RFC8941] 	number 	RFC 8941 	No
        (YES) sf-integer 	structured fields integer as defined in [RFC8941] 	number 	RFC 8941 	No
        (YES) sf-string 	structured fields string as defined in [RFC8941] 	string 	RFC 8941 	No
        (YES) sf-token 	structured fields token as defined in [RFC8941] 	string 	RFC 8941 	No
        (YES) time-local 	RFC3339 time without the timezone component 	string 	RFC 3339 	No
        (YES) time 	time as defined by full-time - RFC3339 	string 	JSON Schema 	No
        (YES) uint16 	unsigned 16-bit integer 	number 	OAS 	No
        (YES) uint32 	unsigned 32-bit integer 	number 	OAS 	No
        (YES) uint64 	unsigned 64-bit integer 	number, string 	OAS 	No
        (YES) uint8 	unsigned 8-bit integer 	number 	OAS 	No
        (YES) unixtime 	seconds since Jan 1st 1970 - IEEE1003.1-2024/POSIX.1-2024 	number, string 	IEEE1003.1-2024 	No
        (YES) uri-reference 	A URI reference as defined in RFC3986 	string 	JSON Schema 	No
        (YES) uri-template 	A URI Template as defined in RFC6570 	string 	JSON Schema 	No
        (YES) uri 	A Uniform Resource Identifier as defined in RFC3986 	string 	JSON Schema 	No
        (YES) uuid 	A Universally Unique IDentifier as defined in RFC4122 	string 	JSON Schema 	No
         */

        when(format){
            "uuid" -> return UUIDGene(name)
            "uri" -> return UriGene(name)
            "email" -> return createEmailGene(name, options)
            //unsigned bounded integers (signed int8/int16/int32/int64)
            "uint8" -> return IntegerGene(name, min = 0, max = 255)
            "uint16" -> return IntegerGene(name, min = 0, max = 65535)
            "uint32" -> return LongGene(name, min = 0L, max = 4294967295L)
            //BigIntegerGene is internally Long-bounded, so the full uint64 max (2^64-1) is not
            //representable; cap at Long.MAX_VALUE, which is the effective range the gene supports
            "uint64" -> return BigIntegerGene(name, min = BigInteger.ZERO, max = BigInteger.valueOf(Long.MAX_VALUE))
            //string formats sampled via regex. These are not full RFC validators; they just
            //need to produce syntactically valid values.
            //idn-hostname allows Unicode, but here we sample the ASCII subset (still valid)
            "hostname", "idn-hostname" -> return regexGene(name, "^[a-z][a-z0-9]{0,9}(\\.[a-z][a-z0-9]{0,9}){0,3}$")
            //base64url length cannot be 4k+1; groups of 4 plus a final 2- or 3-char quantum
            "base64url" -> return regexGene(name, "^(?:[A-Za-z0-9_-]{4})*[A-Za-z0-9_-]{2,3}$")
            "json-pointer" -> return regexGene(name, "^(/[a-zA-Z0-9]{1,5}){0,4}$")
            "media-range" -> return regexGene(name, "^[a-z]{1,10}/[a-z0-9][a-z0-9.+-]{0,9}$")
            //iri-reference allows Unicode; here we sample the ASCII subset (an absolute http/https URI)
            "uri-reference", "iri-reference" -> return regexGene(name, "^https?://[a-z]{2,8}\\.[a-z]{2,4}(/[a-z0-9]{1,8}){0,3}$")
            //a trivial literal string is itself a valid ECMA-262 regex
            "regex" -> return regexGene(name, "^[a-z0-9]{1,10}$")
            //RFC8941 structured-field boolean is serialized as exactly '?0' or '?1'
            "sf-boolean" -> return regexGene(name, "^\\?[01]$")
            //iri allows Unicode; here we sample the ASCII subset (an absolute http/https URI)
            "iri" -> return regexGene(name, "^https?://[a-z]{2,8}\\.[a-z]{2,4}(/[a-z0-9]{1,8}){0,3}$")
            //idn-email allows Unicode; here we sample the ASCII subset
            "idn-email" -> return regexGene(name, "^[a-z0-9]{2,8}@[a-z0-9]{2,8}\\.[a-z]{2,4}$")
            //relative JSON pointer: a non-negative integer followed by an optional JSON pointer
            "relative-json-pointer" -> return regexGene(name, "^(0|[1-9][0-9]{0,2})(/[a-zA-Z0-9]{1,5}){0,4}$")
            //RFC8941 sf-string: printable ASCII wrapped in double quotes
            "sf-string" -> return regexGene(name, "^\"[a-z0-9 ]{0,10}\"$")
            //RFC8941 sf-token: starts with ALPHA or '*', then token characters
            "sf-token" -> return regexGene(name, "^[a-zA-Z*][a-zA-Z0-9!#%&'*+.^_|~:/-]{0,15}$")
            //RFC8941 sf-binary: standard base64 wrapped in colons
            "sf-binary" -> return regexGene(name, "^:(?:[A-Za-z0-9+/]{4})+:$")
            //RFC6570 URI template: http/https URI whose path segments are literals or {var} expressions
            "uri-template" -> return regexGene(name, "^https?://[a-z]{2,8}\\.[a-z]{2,4}(/(?:[a-z0-9]{1,8}|\\{[a-z][a-z0-9]{0,7}\\})){1,4}$")
            //decimal numbers as BigDecimalGene (precision = total significant digits, scale = fraction digits)
            "decimal" -> return BigDecimalGene(name, precision = 12, scale = 4)
            "decimal128" -> return BigDecimalGene(name, precision = 34, scale = 10)
            //RFC8941 sf-decimal: at most 12 integer digits and 3 fractional digits
            "sf-decimal" -> return BigDecimalGene(name, precision = 15, scale = 3)
            //time and date-time without/with timezone, reusing the existing datetime genes
            "time" -> return TimeGene(name, format = FormatForDatesAndTimes.RFC3339, onlyValidTimes = !options.invalidData)
            "time-local", "local-time" -> return TimeGene(name, format = FormatForDatesAndTimes.ISO_LOCAL, onlyValidTimes = !options.invalidData)
            "date-time-local" -> return DateTimeGene(name, onlyValid = !options.invalidData, format = FormatForDatesAndTimes.ISO_LOCAL)
            //RFC3339 duration (a full ISO-8601 duration)
            "duration" -> return regexGene(name, "^P[1-9][0-9]{0,2}Y[1-9][0-9]{0,2}M[1-9][0-9]{0,2}DT[1-9][0-9]{0,2}H[1-9][0-9]{0,2}M[1-9][0-9]{0,2}S$")
            //RFC7231 IMF-fixdate. Day 01-28 is valid in every month, so the calendar date is always valid.
            "http-date" -> return regexGene(name, "^(Mon|Tue|Wed|Thu|Fri|Sat|Sun), (0[1-9]|1[0-9]|2[0-8]) (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) [0-9]{4} ([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9] GMT$")
            //IPv4 via the existing InetGene (four octets 0-255)
            "ipv4" -> return InetGene(name)
            //IPv6 in full 8-group form (no '::' compression), which is always valid
            "ipv6" -> return regexGene(name, "^([0-9a-f]{1,4}:){7}[0-9a-f]{1,4}$")
            //non-negative epoch seconds
            "unixtime" -> return LongGene(name, min = 0L)
            //an integer exactly representable as an IEEE-754 double: |n| <= 2^53
            "double-int" -> return LongGene(name, min = -9007199254740992L, max = 9007199254740992L)
            //RFC8941 sf-integer: at most 15 digits
            "sf-integer" -> return LongGene(name, min = -999999999999999L, max = 999999999999999L)
            //free-form markup text; any string is valid commonmark/html
            "commonmark", "html" -> return StringGene(name)
        }

        return null
    }

    /**
     * Build a gene that samples strings matching the given JVM regex.
     * Used for advanced string formats where we only need to produce syntactically valid values,
     * not to strictly validate every RFC edge case.
     * Since [org.evomaster.core.parser.RegexHandler.createGeneForJVM] can throw on unsupported regexes,
     * this method can also throw. This should only be used for constants defined by us.
     */
    private fun regexGene(name: String, regex: String): Gene {
        return RegexHandler.createGeneForJVM(regex).apply { this.name = name }
    }

    private fun createEmailGene(
        name: String,
        options: Options? = null
    ): Gene {

        /*
            A new EmailGene might be on overkill if we can just use a regex.
            However, RFC5321 is quite complex.
            This regex is quite simple, but should do.
            After all, here we just need to sample valid emails, and not verify
            if a string is a valid email.
         */
        return RegexHandler.createGeneForJVM("[A-Za-z0-9]{2,}@[A-Za-z0-9]+\\.[A-Za-z]{2,}")
            .apply { this.name = name }
    }

    /**
     * @param referenceTypeName is the name of object type
     */
    private fun createObjectGene(name: String,
                                 schema: Schema<*>,
                                 schemaHolder: RestSchema,
                                 currentSchema: SchemaOpenAPI,
                                 history: Deque<String>,
                                 referenceTypeName: String?,
                                 options: Options,
                                 examples: List<Pair<Any,String?>>,
                                 messages: MutableList<String>
    ): Gene {

        val fields = schema.properties?.entries?.map {
            possiblyOptional(
                getGene(it.key, it.value, schemaHolder,currentSchema, history, referenceClassDef = null, options = options, messages = messages),
                schema.required?.contains(it.key)
            )
        } ?: listOf()


        /*
            additional properties could be

            from OpenAPI Specification v3.1.0 https://spec.openapis.org/oas/latest.html
            1 - A free-form query parameter, allowing undefined parameters of a specific type:
                eg, {
                      "in": "query",
                      "name": "freeForm",
                      "schema": {
                        "type": "object",
                        "additionalProperties": {
                          "type": "integer"
                        },
                      },
                      "style": "form"
                    }

            2 - Model with Map/Dictionary Properties
                eg, {
                      "type": "object",
                      "additionalProperties": {
                        "type": "string"
                      }
                    }

                    {
                      "type": "object",
                      "additionalProperties": {
                        "$ref": "#/components/schemas/ComplexModel"
                      }
                    }

             from https://json-schema.org/understanding-json-schema/reference/object.html
             3 - The additionalProperties keyword is used to control the handling of extra stuff,
             that is, properties whose names are not listed in the properties keyword
             or match any of the regular expressions in the patternProperties keyword.
             By default any additional properties are allowed.

             The value of the additionalProperties keyword is a schema that will be used to validate
             any properties in the instance that are not matched by properties or patternProperties.
             Setting the additionalProperties schema to false means no additional properties will be allowed.

             note that the latest version (ie, OpenAPI 3.1.0) does not support patternProperties yet
             see more with https://docs.readme.com/docs/openapi-compatibility-chart
         */

        var additionalFieldTemplate : PairGene<StringGene, Gene>? = null
        var valueTemplate : Gene? = null

        //    Can be either a boolean or a Schema
        val additional = schema.additionalProperties

        if (additional == null || (additional is Boolean && additional)) {
            /*
                if 'false', no other fields besides the specified ones can be added.
                if 'true', then any kind of extra field can be added
                Default is 'true' if not specified.
              */
            /*
                FIXME need to fix few things in ObjectGene before we can have this.
                TODO once fixed, put this back, and reenable failing test in
                core-it/src/test/kotlin/org/evomaster/core/problem/rest/body/BodyTest.kt
             */
//               val name = "valueTemplate"
//               valueTemplate = ChoiceGene(name, listOf(
//                   StringGene("${name}_string"),
//                   BooleanGene("${name}_boolean"),
//                   IntegerGene("${name}_integer"),
//                   DoubleGene("${name}_double"),
//               ))
        }

        if (additional is Schema<*>) {
            /*
               support additionalProperties with schema
            */
            if (!additional.`$ref`.isNullOrBlank()) {
                valueTemplate = createObjectFromReference(
                    "valueTemplate",
                    additional.`$ref`,
                    schemaHolder,
                    currentSchema,
                    history,
                    options = options,
                    examples = examples,
                    messages = messages)

            }else if(!additional.type.isNullOrBlank() || additional.types?.isNotEmpty() == true){
                valueTemplate = getGene(
                    "valueTemplate",
                    additional,
                    schemaHolder,
                    currentSchema,
                    history,
                    null,
                    options = options,
                    messages = messages)
            }
        }
        /*
            TODO could add extra fields for robustness testing,
            with and without following the given schema for their type
         */

        if(valueTemplate != null){
            additionalFieldTemplate= PairGene(
                "template",
                StringGene("keyTemplate"),
                valueTemplate.copy())
        }

        // Same as above: skip XML attribute detection when XML support is disabled, so the object
        // is assembled as a plain ObjectGene (pre-XML-support behaviour).
        val attributeNames = if (options.enableXmlWithAttributesSupport) {
            schema.properties
                ?.filter { (_, propSchema) -> propSchema.xml?.attribute == true }
                ?.map { it.key }
                ?: emptyList()
        } else {
            emptyList()
        }

        if (attributeNames.isNotEmpty()) {
            return ObjectWithAttributesGene(
                name = name,
                fixedFields = fields,
                refType = if (schema is ObjectSchema) referenceTypeName ?: schema.title else null,
                isFixed = true,
                template = null,
                additionalFields = null,
                attributeNames = attributeNames.toSet()
            )
        }

        return assembleObjectGeneWithConstraints(
            name,
            schema,
            fields,
            additionalFieldTemplate,
            schemaHolder,
            currentSchema,
            history,
            referenceTypeName,
            options,
            examples,
            messages
        )

    }

    /**
     * handled constraints include
     *      - allOf
     *      - anyOf
     *      - oneOf
     *      - not
     */
    private fun assembleObjectGeneWithConstraints(
        name: String,
        schema: Schema<*>,
        fields: List<Gene>,
        additionalFieldTemplate: PairGene<StringGene, Gene>?,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        history: Deque<String>,
        referenceTypeName: String?,
        options: Options,
        examples: List<Pair<Any,String?>>,
        messages: MutableList<String>
    ) : Gene{
        /*
            TODO discriminator
            https://spec.openapis.org/oas/latest.html#discriminator-object
         */

        if (!options.enableConstraintHandling){
            return assembleObjectGene(name, options, schema, fields, additionalFieldTemplate, referenceTypeName, examples, messages)
        }

        /*
            THIS IS VERY TRICKY
            in theory, the use of allOf/anyOf/oneOf/not provides a rich language where many different kinds of
            constraints can be specified.
            this is the case when "const" is used in schemas to specify particular values, e.g., oneOf could be then
            used to specify only particular combinations of field values.
            the use of "const" is also quite tricky with "not", as can use to say some specific value combinations are not valid.
            furthermore, those keywords are NOT mutually exclusive.

            support all possible constraint would be a GIGANTIC piece of work... yet, these kinds of constraints do
            not seem so common, apart for allOf on merging fields.
            TODO we should have full support, but not high priority task
         */

        /*
            A further complication is how to use, and interpret, "examples" values (if any).
            Eg. what to nested referenced $ref objects that have on examples?
            should those be merged/hanled like the fields?
            TODO possibly something to handle (but again, not high priority)
         */

        val allOf = schema.allOf?.map { s->
            getGene(name, s, schemaHolder,currentSchema, history, null, options, messages = messages, examples = examples)
        }

        val anyOf = schema.anyOf?.map { s->
            getGene(name, s, schemaHolder,currentSchema, history, null, options, messages = messages, examples = examples)
        }

        if (!allOf.isNullOrEmpty() && !anyOf.isNullOrEmpty()){
            messages.add("Currently cannot handle allOf and oneOf at same time for a schema with name $name")
        }

        val oneOf = schema.oneOf?.map { s->
            getGene(name, s, schemaHolder,currentSchema, history, null, options = options, messages = messages)
        }

        if (!oneOf.isNullOrEmpty() && (!allOf.isNullOrEmpty() || !anyOf.isNullOrEmpty())){
            messages.add("Currently cannot handle oneOf and allOf/oneOf at same time for a schema with name $name")
        }

        if (!allOf.isNullOrEmpty()){

            if(allOf.size == 1 && fields.isEmpty()){
                //just use it as it is
                return allOf[0]
            }

            val allFields = allOf.mapNotNull {
                when (it) {
                    is ChoiceGene<*> -> extractOriginalObject(it)?.fields
                    is ObjectGene -> it.fields
                    else -> null
                }
            }.flatten()
            val fields = allFields.plus(fields).distinctBy { it.name }
            return assembleObjectGene(name, options, schema, fields, additionalFieldTemplate, referenceTypeName, examples, messages)
        }

        if (!oneOf.isNullOrEmpty()){
            val choices = if (fields.isEmpty())
                oneOf
            else
                listOf(assembleObjectGene(name, options, schema, fields, additionalFieldTemplate, referenceTypeName, examples, messages)).plus(oneOf)

            return ChoiceGene(name, choices)
        }

        if (!anyOf.isNullOrEmpty()){
            val allFields = anyOf.mapNotNull {
                when (it) {
                    is ObjectGene -> it.fields
                    else -> null
                }
            }.flatten()
            /*
                currently, we handle anyOf as oneOf plus all combined one
             */

            val choices = if (anyOf.size > 1) {
                anyOf.plus(
                    assembleObjectGene(
                        name, options, schema, allFields.plus(fields).distinctBy { it.name },
                        additionalFieldTemplate, referenceTypeName, examples, messages
                    )
                )
            } else {
                anyOf
            }

            return ChoiceGene(name, choices)
//            /*
//                handle all combinations of anyOf
//                comment it out for the moment
//             */
//            return ChoiceGene(name, (1 until 2.0.pow(one.size * 1.0).toInt()).map { i->
//                assembleObjectGene(
//                        name,
//                        schema,
//                        Integer.toBinaryString(i).toCharArray().mapIndexed { index, c ->
//                            if (c == '1'){
//                                one[index].run {
//                                    when (this) {
//                                        is ObjectGene -> this.fields
//                                        is FlexibleObjectGene<*> -> this.fields
//                                        else -> null
//                                    }
//                                }
//                            }else null
//                        }.filterNotNull().flatten(),
//                        additionalFieldTemplate,
//                        referenceTypeName
//                )
//            })
        }

        return assembleObjectGene(name, options, schema, fields, additionalFieldTemplate, referenceTypeName, examples, messages)

        //TODO not
    }

    private fun extractOriginalObject(choice: ChoiceGene<*>): ObjectGene? {
        /*
            this only makes sense if we are in this case:
            Choice( Choice(examples), Object)
            in which we would return Object, null otherwise
         */
        val children = choice.getViewOfChildren()
        if(children.size != 2 || children.none { it is UserExamplesGene && it.isUsedForExamples() }){
            return null
        }
        return children.find { it is ObjectGene } as ObjectGene?
    }

    /**
     * assemble ObjectGene based on [fields] and [additionalFieldTemplate]
     */
    private fun assembleObjectGene(
        name: String,
        options: Options,
        schema: Schema<*>,
        fields: List<Gene>,
        additionalFieldTemplate: PairGene<StringGene, Gene>?,
        referenceTypeName: String?,
        otherExampleValues: List<Pair<Any,String?>>,
        messages: MutableList<String>
    ) : Gene{
        if (fields.isEmpty()) {

            if(options.usingWhiteBox &&
                schema.additionalProperties == null
                || (schema.additionalProperties is Boolean && schema.additionalProperties == true)) {
                //default is true
                return TaintedMapGene(name, TaintInputName.getTaintName(StaticCounter.getAndIncrease()))
            }

            if (additionalFieldTemplate != null){
                return FixedMapGene(name, additionalFieldTemplate)
            }

            messages.add("No fields for object definition: $name")

            //If we get here, it is really something wrong with the schema...
            return FixedMapGene(name, PairGene.createStringPairGene(StringGene(name + "_field"), isFixedFirst = true))
        }

        val mainGene = if (additionalFieldTemplate!=null){
            ObjectGene(name, fields, if(schema is ObjectSchema) referenceTypeName?:schema.title else null, false, additionalFieldTemplate, mutableListOf())
        } else {
            ObjectGene(name, fields, if(schema is ObjectSchema) referenceTypeName?:schema.title else null)
        }

        val defaultValue = if(options.probUseDefault > 0) schema.default else null
        val exampleValue = if(options.probUseExamples > 0) schema.example else null
        val multiExampleValues = if(options.probUseExamples > 0) schema.examples else null

        val examples = mutableListOf<Pair<ObjectGene,String?>>()
        if(exampleValue != null){
            duplicateObjectWithExampleFields(name,mainGene, exampleValue)?.let {
                examples.add(Pair(it,null))
            }
        }
        if(multiExampleValues != null ){
            examples.addAll(multiExampleValues
                .mapNotNull { duplicateObjectWithExampleFields(name,mainGene, it) }
                .map { Pair(it, null) }
            )
        }
        examples.addAll(otherExampleValues
            .mapNotNull { duplicateObjectWithExampleFields(name,mainGene, it.first)
                ?.let { obj ->  Pair(obj,it.second) }
            }
        )

        val v = examples.map { it.first } //values
        val n = examples.map{it.second} // names

        val exampleGene = if(examples.isNotEmpty()){
            ChoiceGene(RestGeneSpecialNames.SCHEMA_EXAMPLES.name, v, valueNames = n)
        } else null
        val defaultGene = if(defaultValue != null){
            duplicateObjectWithExampleFields(RestGeneSpecialNames.DEFAULT.name, mainGene, defaultValue)
        } else null

        /*
            add refClass with title of SchemaObject
            Man: shall we pop history here?
         */
        return createGeneWithExampleAndDefault(exampleGene,defaultGene,mainGene,options,name)
    }

    private fun duplicateObjectWithExampleFields(name: String, mainGene: ObjectGene, exampleValue: Any): ObjectGene? {

        if(exampleValue !is ObjectNode){
            LoggingUtil.uniqueWarn(log, "When building object example, required an ObjectNode, but found a ${exampleValue.javaClass}")
            return null
        }

        val modified = mainGene.fields.map { f ->
            if(exampleValue.has(f.name)){
                val e = exampleValue.get(f.name)
                if(e.isTextual){
                    //WARN: if modify this might need update feedObjectExamplesToDataPool
                    EnumGene<String>(f.name, listOf(asRawString(e.textValue())), 0, false)
                } else if(e.isObject) {
                    val nested = f.getWrappedGene(ObjectGene::class.java)
                    if(nested == null){
                        LoggingUtil.uniqueWarn(log, "When building object example, cannot handle nested object due to gene type: ${f.javaClass}")
                        f.copy()
                    } else {
                        duplicateObjectWithExampleFields(f.name, nested, e)
                            ?: f.copy()
                    }
                } else {
                    EnumGene<String>(f.name, listOf(""+e.toString()), 0, true)
                }
            } else {
                /*
                    TODO: if a parameter is optional, and was not specified in the example,
                    should it be rather skipped? maybe, maybe not... unsure
                 */
                f.copy()
            }
        }
        return ObjectGene(
            name,
            modified,
            mainGene.refType,
            mainGene.isFixed,
            mainGene.template?.copy() as PairGene<StringGene,Gene>?,
            mainGene.additionalFields?.map { it.copy() as PairGene<StringGene,Gene>}?.toMutableList()
        )
    }

    /**
     * handle constraints of schema object
     *
     * see more
     * https://spec.openapis.org/oas/v3.0.3#properties
     * https://spec.openapis.org/oas/latest.html#properties
     *
     * handled constraints include
     *      - minimum (handled by createNonObjectGeneWithSchemaConstraints)
     *      - maximum (handled by createNonObjectGeneWithSchemaConstraints)
     *      - exclusiveMaximum (handled by createNonObjectGeneWithSchemaConstraints)
     *      - exclusiveMinimum (handled by createNonObjectGeneWithSchemaConstraints)
     *      - maxLength (handled by createNonObjectGeneWithSchemaConstraints)
     *      - minLength (handled by createNonObjectGeneWithSchemaConstraints)
     *      - minItems (handled by createNonObjectGeneWithSchemaConstraints)
     *      - maxItems (handled by createNonObjectGeneWithSchemaConstraints)
     *      - uniqueItems (handled by createNonObjectGeneWithSchemaConstraints)
     *      - multipleOf (TODO)
     *      - allOf (handled by [assembleObjectGeneWithConstraints])
     *      - anyOf (handled by [assembleObjectGeneWithConstraints])
     *      - oneOf (handled by [assembleObjectGeneWithConstraints])
     *      - not (OpenAPI not support this yet)
     *
     *
     * TODO Man might handle example/default property as default later
     */
    private fun createGeneWithUnderSpecificTypeAndSchemaConstraints(
        schema: Schema<*>,
        name: String,
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        history: Deque<String>,
        referenceTypeName: String?,
        options: Options,
        collectionTemplate: Gene?,
        isInPath: Boolean,
        examples: List<Pair<Any,String?>>,
        messages: MutableList<String>
    ) : Gene{

        val mightObject = schema.properties?.isNotEmpty() == true || referenceTypeName != null || containsAllAnyOneOfConstraints(schema)
        if (mightObject){
            try {
                return createObjectGene(name, schema, schemaHolder,currentSchema, history, referenceTypeName, options, examples,  messages)
            }catch (e: Exception){
                LoggingUtil.uniqueWarn(log, "fail to create ObjectGene for a schema whose `type` and `format` are under specified with error msg: ${e.message?:"no msg"}")
            }
        }

        LoggingUtil.uniqueWarn(log, "No type/format information provided for '$name'. Defaulting to 'string'")
        return createNonObjectGeneWithSchemaConstraints(schema, name, StringGene::class.java, options = options, collectionTemplate,isInPath, listOf(), messages = messages)
    }

    private fun containsAllAnyOneOfConstraints(schema: Schema<*>) = schema.oneOf != null || schema.anyOf != null || schema.allOf != null

    /**
     * handled constraints include
     *      - minimum
     *      - maximum
     *      - exclusiveMaximum
     *      - exclusiveMinimum
     *      - maxLength
     *      - minLength
     *      - minItems
     *      - maxItems
     *      - uniqueItems
     *
     */
    private fun createNonObjectGeneWithSchemaConstraints(
        schema: Schema<*>,
        name: String,
        geneClass: Class<*>,
        options: Options,
        collectionTemplate: Gene? = null,
        //might need to add extra constraints if in path
        isInPath: Boolean,
        exampleObjects: List<Pair<Any,String?>>,
        format: String? = null,
        messages: MutableList<String>
    ) : Gene{


        val mainGene = createMainGene(options, schema, geneClass, format, name, isInPath, collectionTemplate)

        /*
            See:
            https://swagger.io/docs/specification/adding-examples/
            https://swagger.io/specification/
            https://swagger.io/specification/#schema-object

            TODO This is not a full handling:
            - example/examples can be defined at same level of "schema" object, ie, in a Parameter Object.
              "example" behave the same, whereas "examples" is different (here inside "schema" as an array of values,
              whereas there in a Parameter Object as an array of object definitions).
            - note that the use of "example" inside a Schema Object is deprecated, and can lead to quite a few unexpected and counter
              intuitive behavior. should be avoided.
            - technically there can be "x-example" as well (but that is mainly for older versions of the OpenAPI that
                did not support example/examples keywords as widely as now?)
         */

        val defaultValue = if(options.probUseDefault > 0) schema.default else null
        val exampleValue = if(options.probUseExamples > 0) schema.example else null
        val multiExampleValues = if(options.probUseExamples > 0) schema.examples else null

        //value and optional name
        val examples = mutableListOf<Pair<String,String?>>()

        if(exampleValue != null) {
            val raw = asRawString(exampleValue)
            examples.add(Pair(raw,null))
            val arrayM = if(raw.startsWith("[")) "If you are wrongly passing to it an array of values, " +
                    "the parser would read it as an array string or simply ignore it. "
            else ""
            messages.add("The use of 'example' inside a Schema Object is deprecated in OpenAPI. Rather use 'examples'." +
                    " ${arrayM}Read value: $raw")
            //TODO a problem here is that currently number arrays would be ignored, and so this message would not written.
            //however, would need to check if still the case in future in new versions of the parser
        }
        if(multiExampleValues != null && multiExampleValues.isNotEmpty()){
            //possibly bug in parser, but it was reading strings values double-quoted in this case
            examples.addAll(multiExampleValues.map { Pair(asRawString(it), null) })
        }
        examples.addAll( exampleObjects.map { Pair(asRawString(it.first), it.second) })


        val defaultGene = if(defaultValue != null){
            when{
                NumberGene::class.java.isAssignableFrom(geneClass)
                    -> EnumGene(RestGeneSpecialNames.DEFAULT.name, listOf(defaultValue.toString()),0,true)

                geneClass == StringGene::class.java
                        || geneClass == Base64StringGene::class.java
                        || geneClass == RegexGene::class.java
                    -> EnumGene<String>(RestGeneSpecialNames.DEFAULT.name, listOf(asRawString(defaultValue)),0,false)

                //TODO Arrays
                else -> {
                    messages.add("Unable to handle 'default': ${asRawString(defaultValue)}")
                    null
                }
            }
        } else null

        //values
        val v = examples.map { it.first }
        //optional names
        val n = examples.map { it.second }

        val exampleGene = if(examples.isNotEmpty()){
            when{
                NumberGene::class.java.isAssignableFrom(geneClass)
                    -> EnumGene(RestGeneSpecialNames.SCHEMA_EXAMPLES.name, v,0,true, n)

                geneClass == StringGene::class.java
                        || geneClass == Base64StringGene::class.java
                        || geneClass == RegexGene::class.java
                    -> EnumGene<String>(RestGeneSpecialNames.SCHEMA_EXAMPLES.name, v,0,false, n)

                //TODO Arrays
                else -> {
                    messages.add("Unable to handle 'examples': ${examples.joinToString(" , ")}")
                    null
                }
            }
        } else null

        return createGeneWithExampleAndDefault(exampleGene, defaultGene, mainGene, options, name)
    }

    private fun createMainGene(
        options: Options,
        schema: Schema<*>,
        geneClass: Class<*>,
        format: String?,
        name: String,
        isInPath: Boolean,
        collectionTemplate: Gene?
    ): Gene {

        /*
            exclusiveMinimum and exclusiveMaximum differ between schema version 3.0.0 and 3.1.0
            https://www.openapis.org/blog/2021/02/16/migrating-from-openapi-3-0-to-3-1-0

            Note: in 3.1.0, it is undefined what to do if both minimum and exclusiveMinimum are defined (same issue
            for max). So, here we ARBITRARILY choose to use only the exclusive constraint, as supporting both
            would be too much work with practically no meaningful ROI
         */

        val (minInclusive,minimum) = if(!options.enableConstraintHandling) {
            Pair(true, schema.exclusiveMinimumValue ?: schema.minimum)
        } else  if(schema.exclusiveMinimumValue != null){
            //3.1.0 and above
            Pair(false,schema.exclusiveMinimumValue)
        } else {
            //3.0.0
            Pair(!(schema.exclusiveMinimum ?: false), schema.minimum)
        }

        val (maxInclusive, maximum) = if(!options.enableConstraintHandling) {
            Pair(true, schema.exclusiveMaximumValue ?: schema.maximum)
        } else  if(schema.exclusiveMaximumValue != null){
            //3.1.0 and above
            Pair(false,schema.exclusiveMaximumValue)
        } else {
            //3.0.0
            Pair(!(schema.exclusiveMaximum ?: false),schema.maximum)
        }


        val mainGene = when (geneClass) {
            // number gene
            IntegerGene::class.java -> {
                val minRange: Int
                val maxRange: Int
                if (format == "int8") {
                    minRange = Byte.MIN_VALUE.toInt()
                    maxRange = Byte.MAX_VALUE.toInt()
                } else if (format == "int16") {
                    minRange = Short.MIN_VALUE.toInt()
                    maxRange = Short.MAX_VALUE.toInt()
                } else {
                    minRange = Integer.MIN_VALUE
                    maxRange = Integer.MAX_VALUE
                }

                val minConstraint: Int?
                val maxConstraint: Int?
                if (options.enableConstraintHandling) {
                    minConstraint = minimum?.intValueExact()
                    maxConstraint = maximum?.intValueExact()
                } else {
                    minConstraint = null
                    maxConstraint = null
                }

                val minValue = if (minConstraint != null) maxOf(minConstraint, minRange) else minRange
                val maxValue = if (maxConstraint != null) minOf(maxConstraint, maxRange) else maxRange

                IntegerGene(
                    name,
                    min = minValue,
                    max = maxValue,
                    maxInclusive = maxInclusive,
                    minInclusive = minInclusive
                )
            }

            LongGene::class.java -> LongGene(
                name,
                min = if (options.enableConstraintHandling) minimum?.longValueExact() else null,
                max = if (options.enableConstraintHandling) maximum?.longValueExact() else null,
                maxInclusive = maxInclusive,
                minInclusive = minInclusive
            )

            FloatGene::class.java -> FloatGene(
                name,
                min = if (options.enableConstraintHandling) minimum?.toFloat() else null,
                max = if (options.enableConstraintHandling) maximum?.toFloat() else null,
                maxInclusive = maxInclusive,
                minInclusive = minInclusive
            )

            DoubleGene::class.java -> DoubleGene(
                name,
                min = if (options.enableConstraintHandling) minimum?.toDouble() else null,
                max = if (options.enableConstraintHandling) maximum?.toDouble() else null,
                maxInclusive = maxInclusive,
                minInclusive = minInclusive
            )

            BigDecimalGene::class.java -> BigDecimalGene(
                name,
                min = if (options.enableConstraintHandling) minimum else null,
                max = if (options.enableConstraintHandling) maximum else null,
                maxInclusive = maxInclusive,
                minInclusive = minInclusive
            )

            BigIntegerGene::class.java -> BigIntegerGene(
                name,
                min = if (options.enableConstraintHandling) minimum?.toBigIntegerExact() else null,
                max = if (options.enableConstraintHandling) maximum?.toBigIntegerExact() else null,
                maxInclusive = maxInclusive,
                minInclusive = minInclusive
            )
            // string, Base64StringGene and regex gene
            StringGene::class.java -> buildStringGene(name, options, schema, isInPath)
            Base64StringGene::class.java -> Base64StringGene(name, buildStringGene(name, options, schema, isInPath))
            RegexGene::class.java -> {
                /*
                    TODO handle constraints for regex gene
                    eg,  min and max
                    also, isInPath
                 */
                /*
                    TODO: if the Regex is syntactically invalid, we should warn
                    the user. But, as we do not support 100% regex, might be an issue
                    with EvoMaster. Anyway, in such cases, instead of crashing EM, let's just
                    take it as a String.
                    When 100% support, then tell user that it is his/her fault
                */
                RegexHandler.attemptToCreateGeneForEcma262(schema.pattern)?.apply { this.name = name }
                    ?: buildStringGene(name, options, schema, isInPath) // fallback to StringGene
            }

            ArrayGene::class.java -> {
                if (collectionTemplate == null)
                    throw IllegalArgumentException("cannot create ArrayGene when collectionTemplate is null")
                ArrayGene(
                    name,
                    template = collectionTemplate,
                    uniqueElements = if (options.enableConstraintHandling) schema.uniqueItems ?: false else false,
                    minSize = if (options.enableConstraintHandling) schema.minItems else null,
                    maxSize = if (options.enableConstraintHandling) schema.maxItems else null
                )
            }

            else -> throw IllegalStateException("cannot create gene with constraints for gene:${geneClass.name}")
        }

        if (mainGene.description.isNullOrBlank()) {
            mainGene.description = schema.description
        }
        return mainGene
    }

    private fun createGeneWithExampleAndDefault(
        exampleGene: Gene?,
        defaultGene: Gene?,
        mainGene: Gene,
        options: Options,
        name: String
    ): Gene {
        if (exampleGene == null && defaultGene == null) {
            //no special handling
            return mainGene
        }

        if (exampleGene != null && defaultGene != null) {
            val pd = options.probUseDefault
            val pe = options.probUseExamples
            val pm = 1 - pd - pe
            return ChoiceGene(name, listOf(defaultGene, exampleGene, mainGene), 0, listOf(pd, pe, pm))
        }

        if (exampleGene != null) {
            val pe = options.probUseExamples
            val pm = 1 - pe
            return ChoiceGene(name, listOf(exampleGene, mainGene), 0, listOf(pe, pm))
        }

        if (defaultGene != null) {
            val pd = options.probUseDefault
            val pm = 1 - pd
            return ChoiceGene(name, listOf(defaultGene, mainGene), 0, listOf(pd, pm))
        }

        throw IllegalStateException("BUG: logic error, this code should never be reached")
    }

    private fun asRawString(x : Any) : String {
        val s = x.toString()
        if(s.startsWith("\"") && s.endsWith("\""))
            return s.substring(1, s.length - 1)
        return s
    }

    /**
     * Build a StringGene that represents a char value.
     * Char values are modelled as string of fixed size 1.
     */
    private fun buildStringGeneForChar(
        name: String,
        isInPath: Boolean
    ): StringGene {

        return StringGene(
            name,
            minLength = 1,
            maxLength = 1,
            invalidChars = if(isInPath) listOf('/','.') else listOf()
        )
    }

    private fun buildStringGene(
        name: String,
        options: Options,
        schema: Schema<*>,
        isInPath: Boolean
    ): StringGene {

        /*
            This is bit tricky, as would prevent empty inputs, which are not necessarily invalid.
            In OpenAPI, path variables are always require.
            Sending an empty  /users/ for a /users/{id} might or might not work, and could lead to a 405...
            maybe we skip it, and treat it for a robustness testing
         */
        val defaultMin = if(isInPath) 1 else 0
        //val defaultMin = 0

        return StringGene(
            name,
            maxLength = if (options.enableConstraintHandling) schema.maxLength
                ?: EMConfig.stringLengthHardLimit else EMConfig.stringLengthHardLimit,
            minLength = max(defaultMin, if (options.enableConstraintHandling) schema.minLength ?: 0 else 0),
            invalidChars = if(isInPath) listOf('/','.') else listOf()
        )
            .apply { this.description = schema.description }
    }

    private fun createObjectFromReference(name: String,
                                          reference: String,
                                          schemaHolder: RestSchema,
                                          currentSchema: SchemaOpenAPI,
                                          history: Deque<String> = ArrayDeque(),
                                          options: Options,
                                          examples: List<Pair<Any,String?>>,
                                          messages: MutableList<String>
    ): Gene {

        /*
            The problem in caching objects is that their tree can depend on where they are mounted.
            For example, assume A->B  will not work (ie cycle) if mounted under another object that has
            B as ancestor, eg, D->C->B->X->A.
            An easy case in which this cannot happen is when the target object is a root, ie used directly
            in a parameter and not inside other objects. In such cases, we can cache it.
         */
        val isRoot = history.isEmpty()

        /*
            We need to avoid cycles like A.B.A...
            From root to leaves, how many repeated object should appear on a path?
            TODO Maybe this should be config to experiment with.
            Anyway, it is a problem in scout-api
         */
        val cycleDepth = options.cycleDepth

        if (history.count { it == reference } > cycleDepth) {
            return CycleObjectGene("Cycle for: $reference")
        }

        if (isRoot && refCache.containsKey(reference)) {
            val copy = refCache[reference]!!.copy()
            copy.name = name
            return copy
        }

        /*
            TODO This could be customized in EMConfig
         */
        val depthLimit = 5
        if(history.size == depthLimit){
            return LimitObjectGene("Object-depth limit reached for: $reference")
        }

        try {
            //FIXME should not usi URI. see SchemaUtils
            URI(reference)
        } catch (e: URISyntaxException) {
            LoggingUtil.uniqueWarn(log, "Object reference is not a valid URI: $reference")
        }

        val schema = SchemaUtils.getReferenceSchema(schemaHolder,currentSchema, reference,messages)

        if (schema == null) {
            //token after last /
            val classDef = getClassDef(reference)

            LoggingUtil.uniqueWarn(log, "No $classDef among the object definitions in the OpenApi file")

            return ObjectGene(name, listOf(), classDef)
        }

        history.push(reference)

        val gene = getGene(name, schema, schemaHolder, currentSchema, history, getClassDef(reference), options,  examples = examples, messages = messages)

        if(isRoot) {
            GeneUtils.preventCycles(gene)
            GeneUtils.preventLimit(gene)
            refCache[reference] = gene
        }

        history.pop()

        return gene
    }

    private fun getClassDef(reference: String) = reference.substring(reference.lastIndexOf("/") + 1)


    private fun removeDuplicatedParams(
        schemaHolder: RestSchema,
        currentSchema: SchemaOpenAPI,
        operation: Operation,
        messages: MutableList<String>
    ): List<Parameter> {

        /*
            Duplicates are not allowed, based on combination of "name" and "location".
            https://github.com/OAI/OpenAPI-Specification/blob/3.0.1/versions/3.0.1.md#operationObject
         */

        if (operation.parameters == null) {
            return listOf()
        }

        val selection = mutableListOf<Parameter>()
        val seen = mutableSetOf<String>()
        val duplicates = mutableSetOf<String>()

        operation.parameters.forEach {

            val p = if(it.`$ref` != null)
                SchemaUtils.getReferenceParameter(schemaHolder,currentSchema, it.`$ref`, messages = messages)
            else
                it
            if(p != null) {
                val key = p.`in` + "_" + p.name
                if (!seen.contains(key)) {
                    seen.add(key)
                    selection.add(p)
                } else {
                    duplicates.add(key)
                }
            }
        }

        if (duplicates.isNotEmpty()) {
            messages.add("Operation ${operation.operationId} has ${duplicates.size} repeated parameters: ${duplicates.joinToString()}")
        }

        return selection
    }


    @Deprecated("should be removed, no longer used")
    fun getModelsFromSwagger(swagger: OpenAPI,
                             modelCluster: MutableMap<String, ObjectGene>,
                             options: Options
    ) {
//        modelCluster.clear()
//
//        /*
//            needs to check whether there exist some side-effects
//            if do not clean those, some testDeterminism might fail due to inconsistent warning log.
//         */
//        refCache.clear()
//        dtoCache.clear()
//
//        if (swagger.components?.schemas != null) {
//            swagger.components.schemas
//                    .forEach {
//                        val model = createObjectFromReference(it.key,
//                                it.component1(),
//                                schemaHolder,
//                                currentSchema,
//                                options = options,
//                                examples = listOf(),
//                                messages = mutableListOf()
//                        )
//                        when (model) {
//                            //BMR: the modelCluster expects an ObjectGene. If the result is not that, it is wrapped in one.
//                            is ObjectGene -> modelCluster[it.component1()] = model
//                            //is MapGene<*, *> -> modelCluster.put(it.component1(), ObjectGene(it.component1(), listOf(model)))
//                            //Andrea: this was wrong, as generating invalid genes where writing expectations.
//                            // this is a tmp fix
//                            is FixedMapGene<*, *> -> modelCluster[it.component1()] = ObjectGene(it.component1(), listOf())
//                        }
//
//                    }
//        }
    }

    fun getBasePathFromURL(swagger: OpenAPI): String {
        /*
            TODO would need more general approach, as different HTTP servers could
            have different base paths
         */
        val serverUrl = swagger.servers[0].url
        val basePath: String = try {
            URI(serverUrl).path.trim()
        } catch (e: URISyntaxException) {
            LoggingUtil.uniqueWarn(log, "Invalid URI used in schema to define servers: $serverUrl")
            ""
        }
        return basePath
    }

    /**
     * build a rest action based on the given [url]
     */
    fun buildActionBasedOnUrl(baseUrl: String, id : String, verb: HttpVerb, url: String, skipOracleChecks : Boolean) : RestCallAction?{

        // if the url does not start with baseUrl (i.e., not from SUT), then there might be no point to execute this rest action
        if (!url.startsWith(baseUrl)) return null

        // fragments # are ignored when making HTTP calls
        val uri = URI(url.replaceAfter("#","").removeSuffix("#"))
//        Lazy.assert { "${uri.scheme}://${uri.host}:${uri.port}" == baseUrl }

        val path = RestPath("${uri.scheme}://${uri.host}:${uri.port}${uri.path}".removePrefix(baseUrl.removeSuffix("/")))
        val query : MutableList<Param> = uri.query?.split("&")?.map { q->
            val keyValue = q.split("=")
            if (keyValue.size == 2 && keyValue[0].isNotBlank())
                QueryParam(keyValue[0], StringGene(keyValue[0], keyValue[1]))
            else {
                /*
                    key-value pair is not restricted for query
                    eg, /v2/api-docs?foo is considered as valid
                    see https://datatracker.ietf.org/doc/html/rfc3986#section-3.4
                 */
                log.warn("Currently not supporting a GET RestAction with the url '$url' ," +
                        " as all query parameters should be in the form key=value")
                return null
            }
        }?.toMutableList()?: mutableListOf()
        return RestCallAction(id, verb, path, query, skipOracleChecks= skipOracleChecks)
    }

    private fun getMapStringFromSchemas(schemas: String) : Map<String, String>{
        val objs = mapper.readTree(schemas)
        val maps = mutableMapOf<String, String>()
        objs.fields().forEach { f->
            maps[f.key] = f.value.toString()
        }

        return maps
    }

}
