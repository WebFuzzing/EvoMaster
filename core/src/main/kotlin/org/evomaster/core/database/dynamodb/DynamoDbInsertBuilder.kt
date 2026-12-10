package org.evomaster.core.database.dynamodb

import org.evomaster.client.java.controller.api.dto.database.execution.DynamoDbFailedQuery
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbAttributeValueDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbInsertionKeyBuilder
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbKeyScalarTypeDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbValueTypeDto
import org.evomaster.client.java.instrumentation.shared.DynamoDbAttributeFormat
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.UUIDGene
import org.evomaster.core.search.gene.collection.ArrayGene
import org.evomaster.core.search.gene.collection.HeterogeneousListGene
import org.evomaster.core.search.gene.collection.ProtectedUniqueArrayGene
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.datetime.DateTimeGene
import org.evomaster.core.search.gene.datetime.FormatForDatesAndTimes
import org.evomaster.core.search.gene.datetime.TimeGene
import org.evomaster.core.search.gene.numeric.BigDecimalGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.utils.GeneBuilderUtils
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.gene.wrapper.NullableGene
import org.evomaster.core.search.service.Randomness
import java.math.BigDecimal
import java.util.TreeSet

/** Builds evolvable DynamoDB insertion actions from failed equality reads. */
object DynamoDbInsertBuilder {

    /** Maximum number of significant digits supported by DynamoDB's Number (`N`) data type. */
    private const val DYNAMODB_MAX_NUMBER_PRECISION = 38

    /** Pairs an inferred insertion action with the canonical seedKey of its originating failed query. */
    data class SeededAction(
        val action: DynamoDbAction,
        val seedKey: String
    )
    /**
     * Builds unique, supported DynamoDB insertion actions from failed equality reads.
     * Only absent primary-key values are randomized; inferred values retain their seeds.
     *
     * @param failedQueries failed reads reported by the controller
     * @param existingInsertionKeys keys of insertions that have already been added to the individual
     * @param randomness search randomness used to initialize missing keys
     * @return inferred actions not already represented by [existingInsertionKeys]
     */
    fun buildInsertActions(
        failedQueries: List<DynamoDbFailedQuery>,
        existingInsertionKeys: Set<String> = emptySet(),
        randomness: Randomness = Randomness()
    ): List<DynamoDbAction> = buildSeededInsertActions(failedQueries, existingInsertionKeys, randomness)
        .map { it.action }

    /**
     * Builds unique, supported DynamoDB insertion actions paired with their pre-randomization query
     * seedKeys so callers can track deduplication metadata outside [DynamoDbAction].
     */
    fun buildSeededInsertActions(
        failedQueries: List<DynamoDbFailedQuery>,
        existingInsertionKeys: Set<String> = emptySet(),
        randomness: Randomness = Randomness()
    ): List<SeededAction> = failedQueries
        .mapNotNull { toSeededActionOrNull(it, randomness) }
        .filterNot { it.action.insertionKey() in existingInsertionKeys || it.seedKey in existingInsertionKeys }
        .distinctBy { it.seedKey }
        .distinctBy { it.action.insertionKey() }

    /**
     * Builds insertion actions defaulting to no existing insertion keys.
     *
     * @param failedQueries failed reads reported by the controller
     * @param randomness search randomness used to initialize missing keys
     * @return inferred actions
     */
    fun buildInsertActions(
        failedQueries: List<DynamoDbFailedQuery>,
        randomness: Randomness
    ): List<DynamoDbAction> = buildInsertActions(failedQueries, emptySet(), randomness)

    /**
     * Converts one failed read into an insertion action, or returns null when it is incomplete.
     */
    private fun toSeededActionOrNull(query: DynamoDbFailedQuery, randomness: Randomness): SeededAction? {
        val tableName = query.tableName
        val queryAttributes = query.attributes
        if (tableName.isNullOrBlank() || queryAttributes.isNullOrEmpty()) return null

        val formats = query.attributeFormats
        val attributes = queryAttributes.map { attribute ->
            toAttributeOrNull(attribute, formats) ?: return null
        }

        val seedKey = DynamoDbInsertionKeyBuilder.fromAttributes(tableName, queryAttributes)
        val missingKeys = (query.missingPrimaryKeyAttributes ?: emptyMap()).map { (name, type) ->
            if (name.isNullOrBlank() || attributes.any { it.attributeName == name }) return null
            val format = DynamoDbAttributeFormat.fromValue(formats?.get(name))
            val gene = when (type) {
                DynamoDbKeyScalarTypeDto.STRING -> when (format) {
                    DynamoDbAttributeFormat.DATE_TIME -> DateTimeGene(name, onlyValid = true, format = FormatForDatesAndTimes.RFC3339)
                    DynamoDbAttributeFormat.LOCAL_DATE_TIME -> DateTimeGene(name, onlyValid = true, format = FormatForDatesAndTimes.ISO_LOCAL)
                    DynamoDbAttributeFormat.DATE -> DateGene(name, onlyValidDates = true)
                    DynamoDbAttributeFormat.LOCAL_TIME -> TimeGene(name, onlyValidTimes = true)
                    DynamoDbAttributeFormat.UUID -> UUIDGene(name)
                    else -> if (GeneBuilderUtils.isInstant(query.primaryKeyValueExamples?.get(name))) {
                        DateTimeGene(name, onlyValid = true, format = FormatForDatesAndTimes.RFC3339)
                    } else {
                        StringGene(name, minLength = 1)
                    }
                }
                DynamoDbKeyScalarTypeDto.NUMBER -> buildNumberGene(name, initialValue = null, format = format, defaultWholeNumber = true)
                else -> return null
            }
            DynamoDbAttributeGene(name, DynamoDbValueType.fromKeyScalarDto(type), gene)
        }
        missingKeys.forEach { it.gene.randomize(randomness, false) }

        return SeededAction(DynamoDbAction(tableName, attributes + missingKeys), seedKey)
    }

    /** Converts a supported scalar, set, or composite DynamoDB attribute into its evolvable representation. */
    private fun toAttributeOrNull(
        attribute: DynamoDbAttributeValueDto,
        formats: Map<String, String>?
    ): DynamoDbAttributeGene? {
        val attrName = attribute.attributeName
        if (attrName.isNullOrBlank()) return null
        val dtoType = attribute.type ?: return null
        val type = DynamoDbValueType.fromDto(dtoType)
        if (type == DynamoDbValueType.MAP ||
            type == DynamoDbValueType.LIST ||
            type == DynamoDbValueType.STRING_SET ||
            type == DynamoDbValueType.NUMBER_SET ||
            type == DynamoDbValueType.NULL
        ) {
            val gene = try {
                buildDocumentGene(attrName, attribute)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return DynamoDbAttributeGene(attrName, type, gene)
        }
        val value = attribute.value ?: return null
        val format = DynamoDbAttributeFormat.fromValue(formats?.get(attrName))
        val gene = when (type) {
            DynamoDbValueType.STRING -> buildStringOrFormattedGene(attrName, value, format)
            DynamoDbValueType.NUMBER -> value.toBigDecimalOrNull()?.let {
                buildNumberGene(attrName, initialValue = it, format = format, defaultWholeNumber = false)
            } ?: return null
            DynamoDbValueType.BOOLEAN -> BooleanGene(attrName, value.toBoolean())
            else -> return null
        }

        return DynamoDbAttributeGene(attrName, type, gene)
    }

    /**
     * Builds an EvoMaster gene tree from a composite, set, or null DynamoDB attribute DTO.
     * Maps use fixed-key [ObjectGene]s, lists (including empty `[]`) use mutable-size [HeterogeneousListGene]s
     * protecting inferred seed elements via `minSize`, string/number sets use [ProtectedUniqueArrayGene]s
     * preventing empty sets and duplicates. Null seeds start with an inactive [NullableGene]
     * that can evolve into a string, number, or boolean.
     */
    fun buildDocumentGene(name: String, dto: DynamoDbAttributeValueDto): Gene {
        fun build(currentName: String, currentDto: DynamoDbAttributeValueDto): Gene {
            return when (currentDto.type) {
                DynamoDbValueTypeDto.MAP -> {
                    val fields = currentDto.mapValue?.entries
                        ?.sortedBy { it.key }
                        ?.map { (key, childDto) -> build(key, childDto) }
                        ?: emptyList()
                    ObjectGene(currentName, fields)
                }
                DynamoDbValueTypeDto.LIST -> {
                    val elements = currentDto.listValue?.mapIndexed { index, childDto ->
                        build("${currentName}_$index", childDto)
                    } ?: emptyList()
                    HeterogeneousListGene(
                        name = currentName,
                        elements = elements,
                        isFixed = false,
                        templates = buildScalarTemplates(currentName),
                        minSize = elements.size,
                        maxSize = elements.size + ArrayGene.MAX_SIZE
                    )
                }
                DynamoDbValueTypeDto.STRING_SET -> {
                    val values = currentDto.setValue
                    if (values.isNullOrEmpty()) {
                        throw IllegalArgumentException("DynamoDB string sets cannot be empty")
                    }
                    val elements = values.distinct().mapIndexed { index, element ->
                        StringGene("${currentName}_$index", element)
                    }.toMutableList()
                    ProtectedUniqueArrayGene(
                        name = currentName,
                        template = StringGene("${currentName}_elem"),
                        protectedCount = elements.size,
                        minSize = 1,
                        maxSize = maxOf(ArrayGene.MAX_SIZE, elements.size + ArrayGene.MAX_SIZE),
                        elements = elements
                    )
                }
                DynamoDbValueTypeDto.NUMBER_SET -> {
                    val values = currentDto.setValue
                    if (values.isNullOrEmpty()) {
                        throw IllegalArgumentException("DynamoDB number sets cannot be empty")
                    }
                    val uniqueNumbers = TreeSet<BigDecimal>()
                    values.forEach { element ->
                        val num = element.ifBlank { "0" }.toBigDecimalOrNull()
                            ?: throw IllegalArgumentException("Invalid DynamoDB number set value: $element")
                        uniqueNumbers.add(num)
                    }
                    val elements = uniqueNumbers.mapIndexed { index, num ->
                        BigDecimalGene("${currentName}_$index", num)
                    }.toMutableList()
                    ProtectedUniqueArrayGene(
                        name = currentName,
                        template = BigDecimalGene("${currentName}_elem"),
                        protectedCount = elements.size,
                        minSize = 1,
                        maxSize = maxOf(ArrayGene.MAX_SIZE, elements.size + ArrayGene.MAX_SIZE),
                        elements = elements
                    )
                }
                DynamoDbValueTypeDto.NULL, null -> {
                    NullableGene(currentName, buildScalarChoice(currentName), isActive = false)
                }
                DynamoDbValueTypeDto.STRING -> {
                    StringGene(currentName, currentDto.value ?: "")
                }
                DynamoDbValueTypeDto.NUMBER -> {
                    val num = currentDto.value?.ifBlank { "0" }?.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    BigDecimalGene(currentName, num)
                }
                DynamoDbValueTypeDto.BOOLEAN -> {
                    BooleanGene(currentName, currentDto.value?.toBoolean() ?: false)
                }
            }
        }

        return build(name, dto)
    }

    /** Builds the flat scalar templates used for list growth and null mutations. */
    private fun buildScalarTemplates(name: String): List<Gene> = listOf(
        StringGene("${name}_s"),
        BigDecimalGene("${name}_n"),
        BooleanGene("${name}_b")
    )

    /** Builds the scalar alternatives used for null mutations. */
    private fun buildScalarChoice(name: String): ChoiceGene<Gene> = ChoiceGene(
        name,
        buildScalarTemplates(name)
    )

    /**
     * Builds a formatted gene or fallback [StringGene] for a DynamoDB string attribute.
     * Unparseable or unrepresentable seed values retain [StringGene] so the seeded predicate value is preserved.
     */
    private fun buildStringOrFormattedGene(name: String, value: String, format: DynamoDbAttributeFormat?): Gene =
        when (format) {
            DynamoDbAttributeFormat.DATE_TIME -> GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull(name, value)
            DynamoDbAttributeFormat.LOCAL_DATE_TIME -> GeneBuilderUtils.buildIsoLocalDateTimeGeneOrNull(name, value)
            DynamoDbAttributeFormat.DATE -> GeneBuilderUtils.buildDateGeneOrNull(name, value)
            DynamoDbAttributeFormat.LOCAL_TIME -> GeneBuilderUtils.buildTimeGeneOrNull(name, value)
            DynamoDbAttributeFormat.UUID -> GeneBuilderUtils.buildUuidGeneOrNull(name, value)
            else -> if (GeneBuilderUtils.isInstant(value)) {
                GeneBuilderUtils.buildRfc3339DateTimeGeneOrNull(name, value)
            } else {
                null
            }
        } ?: StringGene(name, value)

    private fun buildNumberGene(
        name: String,
        initialValue: BigDecimal?,
        format: DynamoDbAttributeFormat?,
        defaultWholeNumber: Boolean
    ): BigDecimalGene {
        val bounds = integerBoundsForFormat(format)
        if (bounds != null && (initialValue == null || initialValue.stripTrailingZeros().scale() <= 0)) {
            val (minBound, maxBound) = bounds
            val fitsBounds = initialValue == null ||
                ((minBound == null || initialValue >= minBound) && (maxBound == null || initialValue <= maxBound))
            val effectiveMin = if (fitsBounds) minBound else null
            val effectiveMax = if (fitsBounds) maxBound else null
            return BigDecimalGene(
                name = name,
                value = initialValue,
                min = effectiveMin,
                max = effectiveMax,
                floatingPointMode = false,
                precision = DYNAMODB_MAX_NUMBER_PRECISION,
                scale = 0
            )
        }
        return if (defaultWholeNumber) {
            BigDecimalGene(
                name = name,
                value = initialValue,
                floatingPointMode = false,
                precision = DYNAMODB_MAX_NUMBER_PRECISION,
                scale = 0
            )
        } else {
            BigDecimalGene(name, initialValue)
        }
    }

    /**
     * Returns `(min, max)` bounds for integer attribute formats, or `null` when unknown/unbounded.
     */
    private fun integerBoundsForFormat(format: DynamoDbAttributeFormat?): Pair<BigDecimal?, BigDecimal?>? = when (format) {
        DynamoDbAttributeFormat.INT8 -> BigDecimal.valueOf(Byte.MIN_VALUE.toLong()) to BigDecimal.valueOf(Byte.MAX_VALUE.toLong())
        DynamoDbAttributeFormat.INT16 -> BigDecimal.valueOf(Short.MIN_VALUE.toLong()) to BigDecimal.valueOf(Short.MAX_VALUE.toLong())
        DynamoDbAttributeFormat.INT32 -> BigDecimal.valueOf(Int.MIN_VALUE.toLong()) to BigDecimal.valueOf(Int.MAX_VALUE.toLong())
        DynamoDbAttributeFormat.INT64 -> BigDecimal.valueOf(Long.MIN_VALUE) to BigDecimal.valueOf(Long.MAX_VALUE)
        DynamoDbAttributeFormat.INTEGER -> null to null
        else -> null
    }
}
