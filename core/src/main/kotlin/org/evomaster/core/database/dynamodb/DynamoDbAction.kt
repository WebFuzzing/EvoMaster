package org.evomaster.core.database.dynamodb

import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbAttributeValueDto
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbDtoUtils
import org.evomaster.client.java.controller.api.dto.database.operations.DynamoDbInsertionKeyBuilder
import org.evomaster.core.search.action.Action
import org.evomaster.core.search.action.EnvironmentAction
import org.evomaster.core.search.gene.BooleanGene
import org.evomaster.core.search.gene.Gene
import org.evomaster.core.search.gene.ObjectGene
import org.evomaster.core.search.gene.UUIDGene
import org.evomaster.core.search.gene.collection.ArrayGene
import org.evomaster.core.search.gene.collection.EnumGene
import org.evomaster.core.search.gene.collection.HeterogeneousListGene
import org.evomaster.core.search.gene.collection.ProtectedUniqueArrayGene
import org.evomaster.core.search.gene.datetime.DateGene
import org.evomaster.core.search.gene.datetime.DateTimeGene
import org.evomaster.core.search.gene.datetime.TimeGene
import org.evomaster.core.search.gene.numeric.BigDecimalGene
import org.evomaster.core.search.gene.placeholder.ImmutableDataHolderGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.gene.wrapper.NullableGene
import java.math.BigDecimal
import java.util.TreeSet

/**
 * An initialization action that inserts one DynamoDB item.
 *
 * Each top-level gene in [genes] represents one item attribute, where [Gene.name] is the
 * attribute name and the gene subtype determines the native DynamoDB attribute type.
 *
 * @property tableName target DynamoDB table
 * @property genes top-level item attribute genes to insert
 */
class DynamoDbAction(
    val tableName: String,
    val genes: List<Gene>
) : EnvironmentAction(listOf()) {

    init {
        addChildren(genes)
    }

    /** Returns the genes that determine the inserted item values. */
    override fun seeTopGenes(): List<Gene> = genes

    /** Creates an independent action with copies of all attribute genes. */
    override fun copyContent(): Action = DynamoDbAction(
        tableName,
        genes.map(Gene::copy)
    )

    /** Returns the descriptive name of this insertion action. */
    override fun getName(): String = "DynamoDB_INSERT_$tableName"

    /** Returns the grouping key for DynamoDB initialization actions. */
    override fun getActionGroupKey(): String = DynamoDbAction::class.java.name

    /** Converts all top-level attribute genes into typed controller DTOs. */
    fun toAttributeDtos(): List<DynamoDbAttributeValueDto> = genes.map(::toDto)

    /**
     * Stable key used to avoid adding the same inferred insertion twice.
     *
     * @return canonical insertion key string
     */
    fun insertionKey(): String = DynamoDbInsertionKeyBuilder.fromAttributes(
        tableName,
        toAttributeDtos()
    )

    companion object {

        /**
         * Converts a DynamoDB attribute [gene] (top-level or nested) into a plain Java/Kotlin value
         * (scalar, map, list, set, or null).
         */
        fun toPlainValue(gene: Gene): Any? = when (gene) {
            is ObjectGene -> linkedMapOf<String, Any?>().apply {
                gene.fixedFields.sortedBy { it.name }.forEach { put(it.name, toPlainValue(it)) }
            }
            is ProtectedUniqueArrayGene<*> -> when (gene.template) {
                is StringGene -> geneToPlainSet(gene, ::geneToPlainString)
                is BigDecimalGene -> geneToPlainSet(gene, ::geneToPlainNumber)
                else -> throw IllegalStateException(
                    "Unsupported ProtectedUniqueArrayGene template: ${gene.template::class.java.simpleName}"
                )
            }
            is ArrayGene<*> -> if (gene.uniqueElements) {
                when (gene.template) {
                    is StringGene -> geneToPlainSet(gene, ::geneToPlainString)
                    is BigDecimalGene -> geneToPlainSet(gene, ::geneToPlainNumber)
                    else -> gene.getViewOfElements().map { toPlainValue(it) }
                }
            } else {
                gene.getViewOfElements().map { toPlainValue(it) }
            }
            is HeterogeneousListGene -> gene.elements.map { toPlainValue(it) }
            is NullableGene -> if (gene.isActive) toPlainValue(gene.gene) else null
            is ChoiceGene<*> -> toPlainValue(gene.activeGene())
            is ImmutableDataHolderGene -> when (gene.value) {
                "null" -> null
                "[]" -> emptyList<Any?>()
                else -> throw IllegalStateException("Unexpected ImmutableDataHolderGene value: ${gene.value}")
            }
            is BigDecimalGene -> gene.value
            is BooleanGene -> gene.value
            is StringGene,
            is DateTimeGene,
            is DateGene,
            is TimeGene,
            is UUIDGene,
            is EnumGene<*> -> gene.getValueAsRawString()
            else -> gene.getValueAsRawString()
        }

        /**
         * Converts a DynamoDB attribute [gene] into a typed controller DTO using [Gene.name]
         * as the attribute name.
         */
        fun toDto(gene: Gene): DynamoDbAttributeValueDto =
            DynamoDbDtoUtils.fromPlainValue(gene.name, toPlainValue(gene))

        private fun geneToPlainString(gene: Gene): String = gene.getValueAsRawString()

        private fun geneToPlainNumber(gene: Gene): BigDecimal =
            (gene as? BigDecimalGene)?.value ?: BigDecimal(gene.getValueAsRawString())

        private fun <T : Comparable<T>> geneToPlainSet(
            gene: Gene,
            convert: (Gene) -> T
        ): Set<T> {
            val elements = when (gene) {
                is ArrayGene<*> -> gene.getViewOfElements()
                is HeterogeneousListGene -> gene.elements
                else -> listOf(gene)
            }
            val sorted = TreeSet<T>()
            elements.mapTo(sorted, convert)
            return LinkedHashSet(sorted)
        }
    }
}
