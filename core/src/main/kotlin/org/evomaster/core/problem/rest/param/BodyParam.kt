package org.evomaster.core.problem.rest.param

import org.evomaster.core.problem.rest.data.MinimalFiles
import org.evomaster.core.problem.util.HttpWsUtil
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.problem.api.param.Param
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_FORM
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_JSON
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_MULTIPART
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_OCTET_STREAM
import org.evomaster.core.problem.util.HttpWsUtil.CONTENT_TYPE_TEXT_PLAIN
import org.evomaster.core.problem.util.HttpWsUtil.extensionForContentType
import org.evomaster.core.problem.util.HttpWsUtil.isContentTypeForm
import org.evomaster.core.problem.util.HttpWsUtil.isContentTypeJson
import org.evomaster.core.problem.util.HttpWsUtil.isContentTypeMultipartForm
import org.evomaster.core.problem.util.HttpWsUtil.isContentTypeTextPlain
import org.evomaster.core.problem.util.HttpWsUtil.isContentTypeXml
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.collection.ArrayGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.placeholder.CycleObjectGene
import org.evomaster.core.search.gene.wrapper.CustomMutationRateGene
import org.evomaster.core.search.gene.wrapper.OptionalGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets


/**
 * Info of a part of a multipart/form-data body, taken from the OpenAPI schema.
 *
 * @param isFile whether the part needs a "filename" in its Content-Disposition
 * @param declaredContentTypes from `encoding[<property>].contentType`, as it can be a comma-separated list
 */
data class PartMeta(
    val isFile: Boolean,
    val declaredContentTypes: List<String> = listOf()
)


class BodyParam(gene: Gene,
                typeGene: EnumGene<String>,
                /* this gene is meant to allow the BodyParam to present incorrect (i.e. unquoted)
                  string bodies.
                 */
                removeQuotesGene: CustomMutationRateGene<BooleanGene>? = null,
                /**
                 * Info of each part of a multipart/form-data body, by property name.
                 * Empty if multipart support is disabled.
                 */
                val parts: Map<String, PartMeta> = mapOf(),
                /**
                 * Whether to add JSON, x-www-form-urlencoded and multipart (if [parts]) as extra options,
                 * to try only once the declared ones get a 415
                 */
                withFallbackContentTypes: Boolean = false,
                /**
                 * Only for copies, as then [typeGene] already has the processed options
                 */
                declaredForCopy: List<String>? = null
) : Param("body", gene) {

    companion object {
        val log: Logger = LoggerFactory.getLogger(BodyParam::class.java)

        //fixed, to keep generated tests stable
        const val DEFAULT_BOUNDARY = "EvoMasterBoundary7f3a"

        private const val CRLF = "\r\n"

        private const val ANY_TYPE = "*/*"
    }

    constructor(genes: List<Gene>) : this(genes[0], genes[1] as EnumGene<String>, genes[2] as CustomMutationRateGene<BooleanGene>?){
        if(genes.size != 3){
            throw IllegalArgumentException("Must get 3 genes as input, got ${genes.size}")
        }
    }

    val contentTypeGene : EnumGene<String>

    val notSupportedContentTypes : List<String>

    /**
     * Options to use as long as none of them gets a 415. The other values of [contentTypeGene] are fallbacks.
     * Besides the types in the schema, it has multipart if there is any file in [parts].
     */
    val declaredContentTypes: List<String>

    /**
     * This is to handle a very common bug in few Java REST frameworks.
     * They might declare to take as input a JSON string when OpenAPI schema is automatically
     * generated, but then they actually handle the body payload as a TEXT
     */
    val contentRemoveQuotesGene: CustomMutationRateGene<BooleanGene>

    init {

        val isObject = isObjectBody()

        //with an object, */* is handled as JSON or multipart
        notSupportedContentTypes = typeGene.values.filter { !isSupportedType(it) && !(isObject && it == ANY_TYPE) }

        declaredContentTypes = declaredForCopy ?: declaredOptions(typeGene.values, isObject)

        val options = if (declaredForCopy != null) {
            typeGene.values
        } else if (withFallbackContentTypes) {
            declaredContentTypes + fallbackOptions(isObject)
        } else {
            declaredContentTypes
        }

        contentTypeGene = EnumGene(typeGene.name, options, typeGene.index)
        if(typeGene.initialized) contentTypeGene.markAllAsInitialized()
        // local id of typeGene needs to be assigned for the newly created contenTypeGene since it is from copy
        if (typeGene.hasLocalId()) contentTypeGene.setLocalId(typeGene.getLocalId())
        addChild(contentTypeGene)

        contentRemoveQuotesGene = removeQuotesGene
            ?: CustomMutationRateGene(
                    "sendUnquoteJsonStringWrapper",
                    //this should be set once randomized, but then not changed during search via mutation
                    BooleanGene("sendUnquoteJsonString", false), 0.0
                )
        addChild(contentRemoveQuotesGene)
    }

    private fun isObjectBody() = primaryGene().getWrappedGene(ObjectGene::class.java) != null

    private fun declaredOptions(values: List<String>, isObject: Boolean): List<String> {

        val options = values
            //.filter { isSupportedType(it) } //not supported will be treated as TEXT, to avoid useless 415 requests
            .filter { it != ANY_TYPE } //this makes no sense as content-type, but it looks like might happen when wrong V2
                                       //is converted to V3
            .toMutableList()

        if (values.any { isContentTypeMultipartForm(it) }) {
            /*
                This is tricky... we have seen cases in V2 in which formData without an explicit
                application/x-www-form-urlencoded  turns by V3 parser into a multipart/form-data.
                This was a major issue that happened for features-service when updating parser
                from V2 to V3.
                So, urlencoded is added as an extra option, and the search decides which one works.
             */
            options.add(CONTENT_TYPE_FORM)
        }

        if (values.contains(ANY_TYPE) && isObject) {
            //any type is accepted, so let the search choose between JSON and multipart
            options.add(CONTENT_TYPE_JSON)
            if (parts.isNotEmpty()) options.add(CONTENT_TYPE_MULTIPART)
        }

        if (options.isEmpty()) {
            /*
                 If no info, we just try with JSON
             */
            options.add(CONTENT_TYPE_JSON)
        }

        if (isObject && parts.values.any { it.isFile } && options.none { isContentTypeMultipartForm(it) }) {
            /*
                A `format: binary` property is most likely a file upload, for which other types might be wrongly declared.
                Cannot rely on a 415 to find it out, eg Spring answers 500 to a JSON if `consumes` is not specified.
             */
            options.add(CONTENT_TYPE_MULTIPART)
        }

        return options.distinct()
    }

    //form and multipart only make sense for objects
    private fun fallbackOptions(isObject: Boolean): List<String> {
        val options = mutableListOf(CONTENT_TYPE_JSON)
        if (isObject) {
            options.add(CONTENT_TYPE_FORM)
            if (parts.isNotEmpty()) options.add(CONTENT_TYPE_MULTIPART)
        }
        return options
    }

    fun isJsonString() : Boolean{
        return isJson() && primaryGene().getWrappedGene(StringGene::class.java) != null
    }

    override fun copyContent(): Param {
        return BodyParam(
            primaryGene().copy(),
            contentTypeGene.copy() as EnumGene<String>,
            contentRemoveQuotesGene.copy() as CustomMutationRateGene<BooleanGene>,
            parts,
            declaredForCopy = declaredContentTypes
        )
    }

    /**
     * Selected value of [contentTypeGene], as it is, ie, not trimmed
     */
    fun selectedContentType(): String = contentTypeGene.values[contentTypeGene.index]

    fun selectContentType(type: String) {
        val i = contentTypeGene.values.indexOf(type)
        if (i < 0) throw IllegalArgumentException("Not an option for content type: $type")
        contentTypeGene.index = i
    }

    override fun seeGenes() = listOf(primaryGene(), contentTypeGene, contentRemoveQuotesGene)

    /**
     * Selected media type, without parameters. For the header value, see [contentTypeHeader]
     */
    fun contentType() = contentTypeGene.getValueAsRawString().trim()

    /**
     * Value of the Content-Type header, ie, including the boundary for multipart
     */
    fun contentTypeHeader(): String =
        if (isMultipartSupported()) "${contentType()}; boundary=${multipartBoundary()}"
        else contentType()

    //multipart is supported only if [parts] is not empty
    private fun isSupportedType(s: String) = isContentTypeJson(s) || isContentTypeXml(s) || isContentTypeTextPlain(s)
            || isContentTypeForm(s) || (isContentTypeMultipartForm(s) && parts.isNotEmpty())

    /*
        FIXME these check could be more precise.
        Need to consider ";" and "vnd" formats, where ending defines the
        type with a "+"
     */

    fun isJson() = isContentTypeJson(contentType())

    fun isXml() = isContentTypeXml(contentType())

    fun isTextPlain() = isContentTypeTextPlain(contentType())

    fun isForm() = isContentTypeForm(contentType())

    fun isMultipartForm() = isContentTypeMultipartForm(contentType())

    fun isMultipartSupported() = isMultipartForm() && parts.isNotEmpty()

    /**
     * [DEFAULT_BOUNDARY], with a numeric suffix if it appears inside a part value
     */
    fun multipartBoundary(): String {
        val values = multipartParts().map { it.leaf.getValueAsRawString() }
        var boundary = DEFAULT_BOUNDARY
        var i = 2
        while (values.any { it.contains(boundary) }) {
            boundary = DEFAULT_BOUNDARY + (i++)
        }
        return boundary
    }

    /**
     * @param repeatedIndex position of the element in an array property, null otherwise
     */
    private class MultipartPart(val name: String, val leaf: Gene, val repeatedIndex: Int?)

    /**
     * Parts to send, in schema order. An array property is sent as one part per element, all with the same name.
     */
    private fun multipartParts(): List<MultipartPart> {
        val obj = primaryGene().getWrappedGene(ObjectGene::class.java) ?: return listOf()
        return obj.fixedFields
            .filter { isPartToBePrinted(it) }
            .flatMap { field ->
                val leaf = field.getLeafGene()
                if (leaf is ArrayGene<*>) {
                    leaf.getViewOfElements()
                        .filter { isPartToBePrinted(it) }
                        .mapIndexed { i, e -> MultipartPart(field.name, e.getLeafGene(), i) }
                } else {
                    listOf(MultipartPart(field.name, leaf, null))
                }
            }
    }

    private fun isPartToBePrinted(g: Gene): Boolean =
        g !is CycleObjectGene
                && (g !is OptionalGene || (g.isActive && g.gene !is CycleObjectGene))
                && g.isPrintable()

    /**
     * Type of the minimal file if one is selected, else declared `encoding` content type, else the OpenAPI default
     */
    private fun partContentType(name: String, leaf: Gene): String {
        val meta = parts[name]
        if (meta?.isFile == true) {
            MinimalFiles.contentTypeOf(leaf.getValueAsRawString(), meta.declaredContentTypes)?.let { return it }
        }
        //a part has a single Content-Type, so the first declared one
        return meta?.declaredContentTypes?.firstOrNull()
            ?: when {
                meta?.isFile == true -> CONTENT_TYPE_OCTET_STREAM
                leaf is ObjectGene -> CONTENT_TYPE_JSON
                else -> CONTENT_TYPE_TEXT_PLAIN
            }
    }

    /**
     * For array elements, the index is added to keep filenames distinct
     */
    private fun partFilename(part: MultipartPart, partContentType: String): String {
        val suffix = if (part.repeatedIndex == null) "" else "_${part.repeatedIndex}"
        return "${part.name}$suffix${extensionForContentType(partContentType)}"
    }

    /**
     * One char per byte, to be sent as ISO-8859-1: text is UTF-8 encoded, files are sent as they are
     */
    private fun asBytes(s: String, isFile: Boolean): String {
        if (!isFile) {
            return String(s.toByteArray(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)
        }
        val sb = StringBuilder()
        s.codePoints().forEach { cp ->
            //0xFF is the highest value of a byte: up to it, a char is already one ISO-8859-1 byte (eg of a minimal file).
            //Above it (eg in a random string), it is not a byte, so it is UTF-8 encoded
            if (cp <= 0xFF) sb.append(cp.toChar())
            else sb.append(asBytes(String(Character.toChars(cp)), false))
        }
        return sb.toString()
    }

    /**
     * The body as a Latin-1 String, see [asBytes]
     */
    private fun renderMultipartBody(targetFormat: OutputFormat?): String {

        val boundary = multipartBoundary()
        val buffer = StringBuilder()

        multipartParts().forEach { part ->

            val partType = partContentType(part.name, part.leaf)

            val value = if (isContentTypeJson(partType)) {
                part.leaf.getValueAsPrintableString(mode = GeneUtils.EscapeMode.JSON, targetFormat = targetFormat)
            } else {
                //raw value, unquoted
                part.leaf.getValueAsRawString()
            }

            val isFile = parts[part.name]?.isFile == true
            val headers = StringBuilder()
            headers.append("--").append(boundary).append(CRLF)
            headers.append("Content-Disposition: form-data; name=\"").append(part.name).append("\"")
            if (isFile) {
                headers.append("; filename=\"").append(partFilename(part, partType)).append("\"")
            }
            headers.append(CRLF)
            headers.append("Content-Type: ").append(partType).append(CRLF)
            headers.append(CRLF)
            buffer.append(asBytes(headers.toString(), false))
            buffer.append(asBytes(value, isFile)).append(CRLF)
        }

        buffer.append("--").append(boundary).append("--").append(CRLF)

        return buffer.toString()
    }

    fun shouldRemoveQuotesInJsonString() = contentRemoveQuotesGene.gene.value && isJsonString()

    fun isStringUsedAsText(mode: GeneUtils.EscapeMode?): Boolean{
        return mode == GeneUtils.EscapeMode.TEXT && primaryGene().getWrappedGene(StringGene::class.java) != null
    }

    fun getRawStringToBeSent(mode: GeneUtils.EscapeMode? = null, targetFormat: OutputFormat? =null) : String{
        val s = getValueAsPrintableString(mode = mode, targetFormat = targetFormat)
        //FIXME
//        if(isStringUsedAsText(mode)){
//            return GeneUtils.removeEnclosedQuotationMarks(s)
//        }
        return s
    }

    fun getValueAsPrintableString(mode: GeneUtils.EscapeMode? = null, targetFormat: OutputFormat? =null): String {

        //built here and not in the gene, as it needs [parts]
        if (mode == GeneUtils.EscapeMode.MULTIPART_FORM_DATA) {
            return if (isMultipartSupported()) {
                renderMultipartBody(targetFormat)
            } else {
                primaryGene().getValueAsPrintableString(mode = GeneUtils.EscapeMode.TEXT, targetFormat = targetFormat)
            }
        }

        val originalValueAsPrintableString =
            primaryGene().getValueAsPrintableString( mode= mode, targetFormat= targetFormat )


        if(shouldRemoveQuotesInJsonString()){ // || isStringUsedAsText(mode)){
            org.evomaster.core.Lazy.assert{originalValueAsPrintableString.startsWith("\"")
                    && originalValueAsPrintableString.endsWith("\"")
                    && originalValueAsPrintableString.length >= 2
            }
            return GeneUtils.removeEnclosedQuotationMarks(originalValueAsPrintableString)
        }

        return originalValueAsPrintableString
    }
}
