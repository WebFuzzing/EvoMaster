package org.evomaster.core.search.gene.collection

import org.evomaster.core.Lazy
import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.problem.util.ParamUtil
import org.evomaster.core.search.gene.*
import org.evomaster.core.search.gene.interfaces.CollectionGene
import org.evomaster.core.search.gene.interfaces.TaintableGene
import org.evomaster.core.search.gene.placeholder.CycleObjectGene
import org.evomaster.core.search.gene.placeholder.LimitObjectGene
import org.evomaster.core.search.gene.root.CompositeGene
import org.evomaster.core.search.gene.string.StringGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.gene.wrapper.ChoiceGene
import org.evomaster.core.search.impact.impactinfocollection.ImpactUtils
import org.evomaster.core.search.service.AdaptiveParameterControl
import org.evomaster.core.search.service.Randomness
import org.evomaster.core.search.service.mutator.MutationWeightControl
import org.evomaster.core.search.service.mutator.genemutation.AdditionalGeneMutationInfo
import org.evomaster.core.search.service.mutator.genemutation.SubsetGeneMutationSelectionStrategy
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 *  A representation of typical array, for a fixed type T, ie, no mixed types are allowed here.
 */
open class ArrayGene<T>(
        /**
         * The name of this gene
         */
        name: String,
        /**
         * The type for this array. Every time we create a new element to add, it has to be based
         * on this template.
         *
         * Note: here the template cannot be a KClass, because we might need to specify constraints on
         * the template (eg ranges for numbers)
         */
        val template: T,

        /**
         * specify whether the elements should be unique
         */
        val uniqueElements : Boolean = false,

        /**
         *  How max elements to have in this array. Usually arrays are unbound, till the maximum int size (ie, 2 billion
         *  elements on the JVM). But, for search reasons, too large arrays are impractical
         *
         *  note that null maxSize means that the maxSize is not restricted,
         *  then we employ the default max size [MAX_SIZE] for handling mutation and randomizing values
         */
        var maxSize: Int? = null,

        var minSize: Int? = null,

        /**
         * The actual elements in the array, based on the template. Ie, usually those elements will be clones
         * of the templated, and then mutated/randomized
         *
         * Man: change var to val to maintain list reference as its children
         *
         */
        elements: MutableList<T> = mutableListOf(),
        protected var openingTag : String = "[",
        protected var closingTag : String = "]",
        protected var separatorTag : String = ", "
) : CollectionGene, CompositeGene(name, elements)
        where T : Gene {

    protected val elements : List<T>
        get() =  children as List<T>

    init {
        if(template is CycleObjectGene || template is LimitObjectGene){
            minSize = 0
            maxSize = 0
            killAllChildren()
        }
        validateCollectionSizeBounds("ArrayGene", name, minSize, maxSize, elements.size)
    }

    companion object{
        val log : Logger = LoggerFactory.getLogger(ArrayGene::class.java)
        const val MAX_SIZE = 5
    }

    /**
     * Should only be called when an action is built, and not during mutation, as it
     * only affect how the gene is going to be represented as a string
     */
    fun modifyPrinting(open: String, close: String, sep: String){
        openingTag = open
        closingTag = close
        separatorTag = sep
    }

    fun forceToOnlyEmpty(){
        maxSize = 0
        killAllChildren()
    }

    override fun checkForLocallyValidIgnoringChildren() : Boolean{
        return elements.size >= (minSize ?: 0)
                && elements.size <= (maxSize ?: Int.MAX_VALUE)
                && !(uniqueElements && hasDuplicateElements())
    }


    /**
     * Remove duplicate elements when [uniqueElements] is enabled, keeping the first occurrence
     * of each distinct element.
     */
    override fun repair() {
        if (!uniqueElements || elements.size <= 1) return

        val kept = mutableListOf<T>()
        val duplicates = mutableListOf<T>()
        for (element in elements) {
            val isDuplicate = isElementApplicableToUniqueCheck(element.getLeafGene()) &&
                kept.any { hasSameLeafValue(it, element) }
            if (isDuplicate) {
                duplicates.add(element)
            } else {
                kept.add(element)
            }
        }
        duplicates.forEach { killChild(it) }
    }

    override fun copyContent(): Gene {
        val copy = ArrayGene(
            name,
            template.copy() as T,
            uniqueElements,
            maxSize,
            minSize,
            elements.map { e -> e.copy() as T }.toMutableList(),
            openingTag = openingTag,
            closingTag = closingTag,
            separatorTag = separatorTag
        )
        if (copy.children.size!=this.children.size) {
            throw IllegalStateException("copy and its template have different size of children, e.g., copy (${copy.children.size}) vs. template (${this.children.size})")
        }
        return copy
    }



    override fun containsSameValueAs(other: Gene): Boolean {
        if (other !is ArrayGene<*>) {
            throw IllegalArgumentException("Invalid gene type ${other.javaClass}")
        }
        if (this::class != other::class) return false
        if (this.template::class.simpleName != other.template::class.simpleName) return false

        if(this.elements.size != other.elements.size) return false

        return this.elements.zip(other.elements) { thisElem, otherElem ->
            thisElem.containsSameValueAs(otherElem)
        }.all { it }
    }


    override fun isMutable(): Boolean {
        /*
            if maxSize is 0, then array cannot be mutated, as it will always be empty.
            If it is greater than 0, it can always be mutated, regardless of whether the
            elements can be mutated: we can mutate between empty and 1-element arrays
         */
        return getMaxSizeOrDefault() > 0
                // it is not mutable if the size could not be changed and none of the element is mutable
                && (!(getMinSizeOrDefault() == getMaxSizeOrDefault() && elements.size == getMinSizeOrDefault() && elements.none { it.isMutable() }))
    }

    override fun randomize(randomness: Randomness, tryToForceNewValue: Boolean) {

        if(maxSize == 0){
            return
        }

        //maybe not so important here to complicate code to enable forceNewValue
        killAllChildren()
        log.trace("Randomizing ArrayGene")
        val n = randomness.nextInt(getMinSizeOrDefault(), getMaxSizeUsedInRandomize())
        repeat(n) {
            val gene = createRandomElement(randomness)
            if (gene != null)
                addElement(gene)
        }
        assert(minSize==null || (minSize!! <= elements.size))
        assert(maxSize==null || (elements.size <= maxSize!!))
    }

    override fun customShouldApplyShallowMutation(
        randomness: Randomness,
        selectionStrategy: SubsetGeneMutationSelectionStrategy,
        enableAdaptiveGeneMutation: Boolean,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo?
    ) : Boolean {

        //shallow mutation changes the size

        // if min == max, the size is not mutable
        if(getMinSizeOrDefault() == getMaxSizeOrDefault() && elements.size == getMinSizeOrDefault()){
            return false
        }

        val p = probabilityToModifySize(selectionStrategy, additionalGeneMutationInfo?.impact)
        return randomness.nextBoolean(p)
    }

    override fun adaptiveSelectSubsetToMutate(randomness: Randomness, internalGenes: List<Gene>, mwc: MutationWeightControl, additionalGeneMutationInfo: AdditionalGeneMutationInfo): List<Pair<Gene, AdditionalGeneMutationInfo?>> {
        /*
            element is dynamically modified, then we do not collect impacts for it now.
            thus for the internal genes, adaptive gene selection for mutation is not applicable
        */
        val s = randomness.choose(internalGenes)
        /*
            TODO impact for an element in ArrayGene
         */
        return listOf(s to additionalGeneMutationInfo.copyFoInnerGene(ImpactUtils.createGeneImpact(s, s.name), s))
    }

    /**
     * leaf mutation for arrayGene is size mutation, i.e., 'remove' or 'add'
     */
    override fun shallowMutate(randomness: Randomness, apc: AdaptiveParameterControl, mwc: MutationWeightControl, selectionStrategy: SubsetGeneMutationSelectionStrategy, enableAdaptiveGeneMutation: Boolean, additionalGeneMutationInfo: AdditionalGeneMutationInfo?) : Boolean{

        if(elements.size < getMaxSizeOrDefault() && (elements.size == getMinSizeOrDefault() || elements.isEmpty() || randomness.nextBoolean())){
            val gene = createRandomElement(randomness) ?: return false
            addElement(gene)
        }else{
            log.trace("Removing gene in mutation")
            killChildByIndex(randomness.nextInt(elements.size)) as T
        }
        return true
    }

    override fun getValueAsPrintableString(previousGenes: List<Gene>, mode: GeneUtils.EscapeMode?, targetFormat: OutputFormat?, extraCheck: Boolean): String {

        val(open,close,sep) = if (mode == GeneUtils.EscapeMode.XML){
            Triple("","","") //In XML mode we avoid printing brackets, since XML objects must be represented only through tags.
        }else{
            Triple(openingTag,closingTag, separatorTag)
        }

        return open +
                elements.map { g ->
                    if (GeneUtils.isGraphQLModes(mode)) {
                        if ((g.getWrappedGene(EnumGene::class.java)!=null))
                            g.getValueAsRawString() else {
                            g.getValueAsPrintableString(previousGenes, mode, targetFormat)
                        }

                    } else {
                        g.getValueAsPrintableString(previousGenes, mode, targetFormat)
                    }
                }.joinToString(sep) +
                close
    }


    /**
     * 1 is for 'remove' or 'add' element
     */
    override fun mutationWeight(): Double {
        return 1.0 + elements.map { it.mutationWeight() }.sum()
    }


    /*
        Note that value binding cannot be performed on the [elements]

        TODO might bind based on value instead of replacing them
     */

    override fun unsafeCopyValueFrom(other: Gene): Boolean {

        if(other is ArrayGene<*> && this::class == other::class && other.template::class.java.simpleName == template::class.java.simpleName){

            killAllChildren()
            val elements = other.elements.mapNotNull { it.copy() as? T}.toMutableList()
            elements.forEach { it.resetLocalIdRecursively() }

            if (!uniqueElements
                || other.uniqueElements
                || !isElementApplicableToUniqueCheck(template.getLeafGene())) {

                addChildren(elements)

            } else{
                val unique = elements.filterIndexed { index, t ->
                    index == elements.indexOfLast { l-> ParamUtil.getValueGene(l).containsSameValueAs(ParamUtil.getValueGene(t)) }
                }
                Lazy.assert { unique.isNotEmpty() }
                addChildren(unique)
            }
            return true
        }
        LoggingUtil.uniqueWarn(log, "cannot bind ArrayGene with the template (${template::class.java.simpleName}) with ${other::class.java.simpleName}")
        return false
    }

    @Deprecated("Do not call directly outside this package. Call setFromStringValue")
    /**
     * To set the Array children from a String.
     * Use [template] to create child [Gene].
     * Use comma (,) separated elements with a space in front of the values as String.
     */
    override fun unsafeSetFromStringValue(value: String): Boolean {
        val elements = value
            .trim()
            .removePrefix(openingTag)
            .removeSuffix(closingTag)
            /*
                the separator tag might have spaces for readability.
                those should be ignored.
                however, if the tag itself is just empty spaces, then cannot ignore them.
             */
            .split(if(separatorTag.isBlank()) separatorTag else separatorTag.trim())
            .map { it.trim() }

        if (elements.isNotEmpty()) {
            killAllChildren()
            when(template) {
                is StringGene -> {
                    addChildren(
                        elements.map {
                            StringGene(name, it)
                                .apply { doInitialize(getSearchGlobalState()?.randomness)}
                        }.toList()
                    )
                }
                is BooleanGene -> {
                    addChildren(
                        elements.map {
                            BooleanGene(name, it.toBoolean())
                                .apply { doInitialize(getSearchGlobalState()?.randomness)}
                        }.toList()
                    )
                }
                else -> {
                    // TODO: Handle other types
                    log.warn("${template::class.java.simpleName} type is not supported in ArrayGene yet.")
                }
            }
            return true
        }
        return false
    }

    /**
     * remove an existing element [element] from [elements]
     */
    open fun removeExistingElement(element: T){
        //this is a reference heap check, not based on `equalsTo`
        if (elements.contains(element)){
            killChild(element)
        }else{
            log.warn("the specified element (${if (element.isPrintable()) element.getValueAsPrintableString() else "not printable"})) does not exist in this array")
        }
    }

    protected open fun createRandomElement(randomness: Randomness) : T? {
        val gene = template.copy() as T
        if(this.initialized){
            gene.doInitialize(randomness)
        } else if(gene.isMutable()) {
            gene.randomize(randomness, false)
        }

        gene.getWrappedGene(TaintableGene::class.java)?.forceNewTaintId()

        if (uniqueElements && doesExist(gene)){
            // this is just best effort in trying to get a non-duplicate
            if(gene is EnumGene<*>){
                //if an enum, just make sure to get a valid value
                val enumSize = gene.values.size
                if(children.size == enumSize){
                    //impossible to add something new. we should avoid doing this already at mutation level
                    LoggingUtil.uniqueUserWarn("cannot create a new unique element for the gene ${this.name} as all enum values are already present")
                    return null
                }
                val taken = children.filterIsInstance<EnumGene<*>>()
                    .map{ it.index}
                    .toSet()
                while(gene.index in taken) {
                    gene.setToNextValue()
                }
            } else if(gene is ChoiceGene<*>){
                val options  = gene.getViewOfChildren()
                    //try to avoid choices with limited options
                    .filter{ it !is EnumGene<*> && it !is BooleanGene}
                if(options.isEmpty()){
                    //can't do much
                    gene.randomize(randomness, true)
                } else {
                    val chosen = randomness.choose(options)
                    val activated = gene.tryToActivateGene(chosen)
                    if(activated){
                        chosen.randomize(randomness, true)
                    }
                }
            } else {
                gene.randomize(randomness, true)
            }
        }

        if (uniqueElements && doesExist(gene)){
            // guaranteeing that we NEVER have a duplicate would be likely too complex.
            // for example, a string has random length, so empty "" has quite a high chances of getting sampled.
            // as such, let's not flood the logs
            log.debug("tried twice, but still cannot create a new unique element for the gene: ${this.name}")
            return null
        }

        return gene
    }

    /**
     * @return whether the active leaf values of [first] and [second] have the same type and value
     */
    protected fun hasSameLeafValue(first: Gene, second: Gene): Boolean {
        val firstLeaf = first.getLeafGene()
        val secondLeaf = second.getLeafGene()
        return firstLeaf.javaClass == secondLeaf.javaClass &&
            firstLeaf.containsSameValueAs(secondLeaf)
    }

    /**
     * @return whether any two elements applicable to uniqueness checking share the same leaf value
     */
    protected fun hasDuplicateElements(): Boolean {
        if (elements.size <= 1) return false
        for (i in 0 until elements.size - 1) {
            if (!isElementApplicableToUniqueCheck(elements[i].getLeafGene())) continue
            for (j in i + 1 until elements.size) {
                if (hasSameLeafValue(elements[i], elements[j])) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * @return if the [gene] does exist in [elements]
     */
    fun doesExist(gene: T): Boolean{
        if (!isElementApplicableToUniqueCheck(gene.getLeafGene())) return false
        return elements.any { hasSameLeafValue(it, gene) }
    }

    /**
     * add an element [element] to [elements]
     */
    fun addElement(element: T){
        checkConstraintsForAdd()
        if (uniqueElements && doesExist(element))
            throw IllegalArgumentException("when uniqueElements is true, cannot add element which exists")

        addChild(element)
    }

    /**
     * add an element [element] to [elements],
     *      if the [element] does not conform with the [template], the addition could fail
     *
     * @return whether the element could be added into this elements
     *
     */
    fun addElement(element: Gene) : Boolean{
        element as? T ?: return false
        checkConstraintsForAdd()
        if (uniqueElements && doesExist(element))
            throw IllegalArgumentException("when uniqueElements is true, cannot add element which exists")
        addChild(element)
        return true
    }

    fun getViewOfElements() = elements.toList()

    override fun isEmpty(): Boolean {
        return elements.isEmpty()
    }

    override fun getSpecifiedMaxSize() = maxSize

    override fun getSpecifiedMinSize() = minSize

    override fun getGeneName() = name

    override fun getSizeOfElements(filterMutable: Boolean): Int {
        if (!filterMutable) return elements.size
        return elements.count { it.isMutable() }
    }

    override fun getMaxSizeOrDefault() = maxSize?: getDefaultMaxSize()

    override fun getMinSizeOrDefault() = minSize?: 0

    override fun getDefaultMaxSize() = (if (getMinSizeOrDefault() >= MAX_SIZE) (getMinSizeOrDefault() + MAX_SIZE) else MAX_SIZE)

    override fun isPrintable(): Boolean {
        return getViewOfChildren().all { it.isPrintable() }
    }
}
