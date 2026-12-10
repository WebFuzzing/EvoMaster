package org.evomaster.core.search.gene

import org.evomaster.core.logging.LoggingUtil
import org.evomaster.core.output.OutputFormat
import org.evomaster.core.search.Individual
import org.evomaster.core.search.StructuralElement
import org.evomaster.core.search.service.AdaptiveParameterControl
import org.evomaster.core.search.service.Randomness
import org.evomaster.core.search.service.mutator.MutationWeightControl
import org.evomaster.core.search.service.mutator.genemutation.AdditionalGeneMutationInfo
import org.evomaster.core.search.service.mutator.genemutation.SubsetGeneMutationSelectionStrategy
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.evomaster.core.Lazy
import org.evomaster.core.problem.enterprise.EnterpriseIndividual
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.search.RootElement
import org.evomaster.core.search.gene.interfaces.PhenotypeDormantGene
import org.evomaster.core.search.gene.interfaces.TaintableGene
import org.evomaster.core.search.gene.utils.GeneUtils
import org.evomaster.core.search.gene.interfaces.WrapperGene
import org.evomaster.core.search.service.SearchGlobalState
import org.evomaster.core.search.service.monitor.ProcessMonitorExcludeField


/**
 *
 * A building block representing one part of an Individual.
 * The terms "gene" comes from the evolutionary algorithm literature
 *
 * When creating a new Gene type, should not extend directly from this class, but rather
 * from [SimpleGene], [CompositeGene] or [CompositeFixedGene], or any of their subclasses.
 * There are test cases to impose this property.
 *
 *
 * TO enable adaptive hypermutation
 * 1. override [mutationWeight] if the gene is not simple gene, e.g., it is complex with many genes inside
 *
 * 2. if the gene has inner genes, then we need to collect impact info.
 * Implement an impact (a subclass of [GeneImpact]) for the new gene to collect impact info for gene mutation.
 * Impact here is referred to how the gene is influencing the fitness.
 * For instance, see [org.evomaster.core.search.impact.impactinfocollection.value.ObjectGeneImpact]
 *  we collect impacts for each field, then could guide on which field to be selected for mutation.
 * See more details in comments of [org.evomaster.core.search.impact.impactinfocollection.GeneImpact]
 *
 * 3. override [mutablePhenotypeChildren] to decide 1) whether to apply selection for the internal genes
 *  2) what candidates are in [this] gene to be selected for mutation, eg, mutable fields for ObjectGene.
 *      More info could be found with comments of the method.
 *
 * 4. with the collected impact info, override [adaptiveSelectSubsetToMutate] to decide which gene to be selected
 *
 */
abstract class Gene(
    /**
     * The name for this gene, mainly needed for debugging.
     * One actual use is for binding, e.g., paremeters in HTTP requests
     */
    var name: String,
    /**
     * The direct node inside this Gene (excluding templates).
     * These children might have their own children.
     * Note that children while have links back to their "parents".
     */
    children: MutableList<out Gene>
) : StructuralElement(
    children,
    { k -> Gene::class.java.isAssignableFrom(k) }
) {

    /*
        TODO Major refactoring still to do:
        - mutation of gene (including hypermutation and innerGene)
        - impact of genes
        - for binding, we ll need tests on Individual (started in core-it)
        - how to print (this is going to be painful...)
        - validity / robustness testing (will need new ChoiceGene)
     */

    companion object {
        private val log: Logger = LoggerFactory.getLogger(Gene::class.java)
    }

    /**
     * Description about the gene.
     */
    var description: String? = null
        set(value) {
            if (!value.isNullOrEmpty()) {
                if (field.isNullOrEmpty()) {
                    field = value
                } else {
                    throw IllegalStateException("Gene description is already set for $name.")
                }
            }
        }

    /**
     * Whether this gene has been initialized, and can be used.
     * Note that gene can have validity constraints, and those might not be satisfied
     * when the constructor of a gene is called to create a new instance.
     */
    var initialized: Boolean = false
        private set

    /**
     * In the scope of [Individual] and not genes in isolation.
     * The current gene could be "bound" to other genes.
     * This means that, if this gene is modified, then ALL the other
     * bound gene must be updated as well.
     * The type can be different, eg strings vs numbers, but still consistent.
     *
     * WARNING: genes are mutable, but here we check for references. this implies
     * NO gene can overridde hashcode.
     *
     * If A is bound to B, then as well B is bound to A.
     * If [this] is A, then binding genes will contain only B, and the binding genes of B
     * will contain [this] A.
     *
     * If A bound (->) B, and B->C, then C->A.
     * If [this] is A, then [this] as binding genes will contain B
     * but not "necessary" C... ???
     * TODO will need to be clarified and tested on all conditions
     *
     * A gene X is never bound to itself.
     *
     * In other words, this relationship is symmetric, transitive but not reflexive
     */
    @ProcessMonitorExcludeField
    private val bindingGenes: MutableSet<Gene> = mutableSetOf()

    init {
        if (name.isBlank()) {
            throw IllegalArgumentException("Empty name for Gene")
        }
    }

    override fun hashCode(): Int {
        //Otherwise bindingGenes will not work
        return super.hashCode()
    }

    /*
        TODO: make sure to call it not only on mutation, but also on printing out
     */
    private fun checkInitialized() {
        if (!initialized)
            throw IllegalStateException("Trying to use a gene that is not initialized")
    }


    /**
     * Return all direct children of this gene.
     * Note that a gene can only have genes inside, and not other types of structural elements.
     * These children might have their own children, and those are NOT directly returned here.
     * If you want to see the whole tree, use flatView().
     *
     * Note that some genes might have special "template" genes, and those are never marked as children.
     *
     * In case one has several children, but only 1 is actually impacting the phenotype, still all the other
     * siblings are returned as well.
     * Think about a disjunction in a regex like A | B | C, only 1 gene would be active.
     * Same thing for Optional and Nullable genes.
     *
     * TODO add tests for this invariant, but might need refactoring of innerGene
     */
    override val children: MutableList<Gene>
        get() = super.children as MutableList<Gene>

    final override fun getViewOfChildren(): List<Gene> = children

    /**
     * Initialize this gene with random data, as well as initializing all
     * of its children, recursively.
     *
     * A gene cannot be used (eg, mutated or printed in the phenotype) before it is initialized
     *
     * if [rand] is provided, the gene will be randomized. this should always be provided, unless
     * you are building tests directly. Otherwise, the default values might not be within the given
     * constraints (if any). For example, a default 0 int would fail a constraint min=42.
     *
     * If a gene is already initialized, this will fail.
     * The reasoning is to avoid building manual tests (eg via seeding) and randomize them
     * by mistake by doing a second doInitialize call.
     * On the other hand, randomize a gene twice (or more) by mistake at initialization is not
     * a huge deal, apart from wasted CPU cycles.
     */
    fun doInitialize(rand: Randomness? = null) {
        if (initialized) {
            throw IllegalStateException("Gene already initialized")
        }
        if (rand != null && requiresRandomInitialization()) {
            randomize(rand, false)
        }
        markAllAsInitialized()
        Lazy.assert { isLocallyValid() }
    }


    override fun addChild(child: StructuralElement) {
        checkChildGeneToAdd(child)
        super.addChild(child)
    }

    override fun addChild(position: Int, child: StructuralElement) {
        checkChildGeneToAdd(child)
        super.addChild(position, child)
    }

    override fun addChildren(position: Int, list: List<StructuralElement>) {
        list.forEach { checkChildGeneToAdd(it) }
        super.addChildren(position, list)
    }

    private fun checkChildGeneToAdd(child: StructuralElement) {
        if (this.initialized && !(child as Gene).initialized) {
            throw IllegalArgumentException("Trying to add non-initialized gene inside an initialized gene")
        }
    }


    /**
     *  this is done once a gene is already initialized, and mounted inside an individual.
     *  this is to deal with all intra-gene dependencies (eg. foreign keys) or when needing
     *  references to global state
     */
    fun doGlobalInitialize() {
        if (!initialized) {
            throw IllegalStateException("The gene was not locally initialized")
        }
        val ind = getRoot()
        if (ind !is Individual) {
            throw IllegalStateException("The gene is not mounted inside an individual")
        }
        if (ind.searchGlobalState == null) {
            throw IllegalStateException("Search Global State was not setup for the individual")
        }

        if (ind !is EnterpriseIndividual || ind.sampleType != SampleType.SEEDED)
            applyGlobalUpdates()

        children.forEach { it.doGlobalInitialize() }
    }

    /**
     * Once the gene is mounted inside an individual, make sure to apply all updates that
     * depend on the other genes and are specific for this one (eg, foreign-key).
     * When this is called, all genes are mounted and locally initialized, but the order in which
     * this global initialization is performed is not guaranteed (for now...)
     */
    protected open fun applyGlobalUpdates() {}

    /*
        TODO needed for copies. check if can be refactored, eg if copyContent enforce the copy of initialized

        will need to be removed / made private, and refactor all its callers
     */
    fun markAllAsInitialized() {
        flatView().forEach { it.initialized = true }
        initialized = true
    }

    /**
     * Make a copy of this gene.
     */
    final override fun copy(): Gene {
        val copy = super.copy()
        if (copy !is Gene)
            throw IllegalStateException("mismatched type: the type should be Gene, but it is ${this::class.java.simpleName}")
        copy.initialized = initialized
        copy.description = description
        //this was incorrect, as subchildren might had different init state compared to this
        //copy.flatView().forEach{it.initialized = initialized}
        return copy
    }

    /*
     * override to force return type Gene
     */
    protected abstract override fun copyContent(): Gene


    override fun postCopy(original: StructuralElement) {
        //rebuild the binding genes
        val root = getRoot()
        if (root is RootElement) {
            /*
                a gene can refer to other genes outside of its tree.
                when we make a copy we need to make sure that we refer to the new gene in the copied
                individual, not the original individual.
                so, this is applied only  when the root is an individual, otherswise skipped, because
                would not be able to find those genes anyway
             */
            val postBinding = (original as Gene).bindingGenes.map { b ->
                val found = root.find(b)
                found as? Gene
                    ?: throw IllegalStateException("mismatched type between template (${b::class.java.simpleName}) and found (${found::class.java.simpleName})")
            }
            bindingGenes.clear()
            bindingGenes.addAll(postBinding)
            Lazy.assert { !bindingGenes.contains(this) }
        } else {
            assert(bindingGenes.isEmpty())
        }


        super.postCopy(original)
    }


    /**
     * Some genes are wrapper to provide extra functionality and control on how genes are sampled, mutated and
     * impacting the phenotype.
     * Here, we search for wrapped child with given type.
     * Note that containers like objects and arrays are not wrappers.
     * See for example Optional and Choice genes.
     *
     * Will return [this] if of the specified type, otherwise [null].
     * Wrapper genes, and only those, will override this method to check their children
     */
    @Suppress("BOUNDS_NOT_ALLOWED_IF_BOUNDED_BY_TYPE_PARAMETER")
    open fun <T, K> getWrappedGene(klass: Class<K>, strict: Boolean = false): T? where T : Gene, T : K {

        if(this is WrapperGene){
            throw RuntimeException("BUG: WrapperGene of type ${this::class.simpleName} dot not override getWrappedGene()")
        }

        if (matchingClass(klass, strict)) {
            return this as T
        }

        return null
    }

    /**
     * Traverse the children of a wrapper gene, and return the leaf gene
     *
     * If [this] is not a [WrapperGene], then always return [this].
     */
    open fun getLeafGene(): Gene {

        if (this is WrapperGene) {
            throw RuntimeException("BUG: WrapperGene of type ${this::class.simpleName} dot not override getLeafGene()")
        }
        return this
    }

    /**
     * Return the gene used for the phenotype.
     * Most of the time this would be `this` gene.
     * Note, it is different from the concept of "wrapper", as the wrapper itself can impact
     * the phenotype.
     *
     * This is mainly used to handle very special cases such as [StringGene] and [SeededGene]
     */
    open fun getPhenotype() : Gene{
        return this
    }


    protected fun matchingClass(klass: Class<*>, strict: Boolean): Boolean {
        if (strict) {
            return this.javaClass == klass
        }
        return klass.isAssignableFrom(this.javaClass)
    }

    /**
     * there might be a need to repair gene based on some constraints, e.g., DateGene and TimeGene
     *
     * TODO likely this will be removed once we deal with ChoiceGene for robustness testing
     *
     * TODO it is actually bit more complicated... not just for robustness (time/date that will need refactoring),
     * but also for intra-children constraints: ie modifying one child might brake constraints in parent,
     * see SqlRangeGene as an example
     */
    open fun repair() {
        //do nothing
    }

    /**
     * Hook invoked right before a selected child gene is mutated inside [standardMutation].
     * Subclasses with cross-child invariants that require rollback on failed mutation checks
     * can capture pre-mutation state here without introducing side effects into [checkValidityAfterMutation].
     */
    protected open fun beforeChildMutation(child: Gene) {
        //do nothing
    }

    /**
     * @return whether the gene is locally valid,
     *  based on any specialized rule for different types of genes, if there exist.
     *  "Locally" here means that the constraints are based only on the current gene and all its children,
     *  but not genes up in the hierarchy and in other actions.
     *
     * For example, for NumberGene, if min and max are specified, the value should be within min..max.
     * For FloatGene with precision 2, the value 10.222 would not be considered as a valid gene.
     *
     * Ideally, all operations would keep a gene locally valid.
     * But, at times, depending on the type of constraints, it might not be possible to guarantee.
     * Warning: sampling a gene at random until is valid could end up in an infinite loop, so should be avoided.
     *
     * Validity is based only internal constraints. if those constraints lead to meaningless data (eg
     * a date object with month index 42), it would still be "valid".
     *
     * Note that, if a gene is valid, then all of its children must be valid as well, regardless of whether
     * they are having any effect on the phenotype.
     */
    fun isLocallyValid(): Boolean {

        if (!checkForLocallyValidIgnoringChildren()) {
            return false
        }

        return getViewOfChildren().all { it.isLocallyValid() }
    }

    /**
     * Force each gene to implement this method.
     * This MUST not directly check the validity of the children, as that is automatically done recursively.
     * However, the "state" of the children might be used when determining the validity of this gene.
     * Ie, a valid child might still make this gene fail its validity.
     * A common example is a when representing a "set", where children must be unique.
     * Two duplicated children would be valid, but the "set" containing them would not.
     */
    protected abstract fun checkForLocallyValidIgnoringChildren(): Boolean


    /**
     *  Verify all constraints (including locals).
     *  This is necessary when constraints involved more than 1 gene, possibly
     *  in different actions.
     */
    fun isGloballyValid(): Boolean {
        if (!isLocallyValid()) {
            return false
        }
        //TODO check bindings

        return flatView().all { it.checkForGloballyValid() }
    }

    override fun callWinstonWolfe() {
        super.callWinstonWolfe()

        removeThisFromItsBindingGenes()
        //TODO in future will deal with FK as well here
    }

    /**
     * We don't force each gene to implement this method, as only a few would have
     * global constraints
     */
    protected open fun checkForGloballyValid() = true

    /**
     * After a gene is mutated, even if it is kept valid, other genes might lose their validity.
     * We could check if the entire individual is globally valid after each mutation.
     * But that would be possibly inefficient.
     * So, this is a more efficient check for side-effects, avoiding whole recomputation.
     */
    fun checkValidityAfterMutation(): Boolean{
        if(!isGloballyValid()) {
            return false
        }

        var ancestor = parent
        while(ancestor is Gene) {
            if(! ancestor.checkForLocallyValidIgnoringChildren()){
                //even if a child is valid, it could break a constraint on parent(s)
                return false
            }
            ancestor = ancestor.parent
        }
        return true
    }


    /*
        TODO shall we remove to default function implementation? to make sure new
        genes are forced to set them up, and not forget about them?
        or can we write invariants which will make tests fail in those cases?
     */

    /**
     * weight for mutation
     * For example, higher the weight, the higher the chances to be selected for mutation
     */
    open fun mutationWeight(): Double = 1.0

    /**
     * Specify if this gene can be mutated during the search.
     * Typically, it will be true, apart from some special cases.
     */
    open fun isMutable() = true

    /**
     * When the gene is sampled, check if it should be randomized.
     * Typically this depends on whether the gene is mutable or not
     */
    open fun requiresRandomInitialization() = isMutable()

    /**
     * Specify if this gene should be printed in the output test.
     * In other words, if this genotype directly influences the
     * phenotype
     */
    open fun isPrintable() = true


    /**
     *
     *   Randomize the content of this gene.
     *   After a gene is randomized, it MUST be locally valid.
     *
     *   @param randomness the source of non-determinism
     *   @param tryToForceNewValue whether we should force the change of value. When we do mutation,
     *          it could otherwise happen that a value is replaced with itself.
     *          This is not 100% enforced, it is more like a "strong recommendation"
     *
     */
    abstract fun randomize(randomness: Randomness, tryToForceNewValue: Boolean)


    /**
     * Return reference to the singleton contain all shared info for the whole search.
     * This is going to be null if the gene is not mounted inside an individual.
     * Otherwise, it MUST not be null.
     */
    fun getSearchGlobalState(): SearchGlobalState? {
        val root = getRoot()
        if (root is Individual) {
            val sgt = root.searchGlobalState
            //assert(sgt != null) //these would fail in integration tests where individuals are created without a sampler
            return sgt
        }
        return null
    }


    /**
     * When mutating a gene, we could mutate its fields (ie shallow mutation) or mutate some of its
     * children (if any).
     */
    private fun shouldApplyShallowMutation(
        randomness: Randomness,
        selectionStrategy: SubsetGeneMutationSelectionStrategy,
        enableAdaptiveGeneMutation: Boolean,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo?
    ): Boolean {

        if (selectionStrategy == SubsetGeneMutationSelectionStrategy.ADAPTIVE_WEIGHT &&
            additionalGeneMutationInfo == null
        ) {
            throw IllegalArgumentException("Trying adaptive weight selection, but with no info as input")
        }

        if (mutablePhenotypeChildren().isEmpty()) {
            //no mutable child, so always apply shallow mutate
            return true
        }

        return customShouldApplyShallowMutation(
            randomness,
            selectionStrategy,
            enableAdaptiveGeneMutation,
            additionalGeneMutationInfo
        )
    }

    /**
     * Determine whether should apply a shallow mutation.
     * Note at this point it has already been checked if there is any child.
     * If there is no child, this method is never called.
     *
     * If the gene has no internal state besides children, then this method should always return false.
     * Otherwise, it should non-deterministically decide whether a shallow mutation (ie mutation
     * of internal variables) is applied or a mutation of children.
     *
     * Note: if the implementation of this method can return true, then must override shallowMutation
     *
     * To get better results, would be important to implement the logic for adaptive mutation, for all genes that
     * need it. But not necessary in first implementation of a new gene.
     * TODO go through every single gene...
     *
     * @param selectionStrategy a strategy to select internal genes to mutate
     * @param enableAdaptiveGeneMutation whether apply adaptive gene mutation, e.g., archive-based gene mutation
     * @param additionalGeneMutationInfo contains additional info for gene mutation
     */
    abstract fun customShouldApplyShallowMutation(
        randomness: Randomness,
        selectionStrategy: SubsetGeneMutationSelectionStrategy,
        enableAdaptiveGeneMutation: Boolean, //FIXME this might not be needed here
        additionalGeneMutationInfo: AdditionalGeneMutationInfo?
    ): Boolean


    /**
     * A mutation is just a small change.
     * Apply a mutation to the current gene.
     * Regarding the gene:
     * 1) there might exist multiple internal genes, i.e.,[mutablePhenotypeChildren].
     *  In this case, we first apply [selectSubsetToMutate] to select a subset of internal genes.
     *  then apply mutation on each of the selected genes.
     * 2) When there is no need to do further selection, we apply [shallowMutate] on the current gene.
     * 3) if either internal genes (ie children impacting phenotype) or current gene (ie with shallowMutate)
     *   can be mutated, the choice is based with different strategies
     *
     *   @param randomness the source of non-determinism
     *   @param apc adatpive parameter control singleton
     *   @param mwc mutation weight control
     *   @param interalGeneSelectionStrategy a strategy to select internal genes to mutate.
     *          In hypermutation, several genes could be mutated at same time.
     *          The choice of what to mutate depends on the "weight" of the genes, and possible on historical data
     *   @param enableAdaptiveGeneValueMutation whether to apply adaptive gene mutation for values (ie, not for choice
     *          of children to mutate with hypermutation), e.g., archive-based gene mutation.
     *          This is the case when using history data when mutating number and string values,
     *          e.g., [HistoryBasedMutationGene]
     *   @param additionalGeneMutationInfo contains additional info for gene mutation
     *          TODO what are the cases in which it is expected to be null? when should it NEVER be null?
     */
    fun standardMutation(
        randomness: Randomness,
        apc: AdaptiveParameterControl,
        mwc: MutationWeightControl,
        childrenToMutateSelectionStrategy: SubsetGeneMutationSelectionStrategy = SubsetGeneMutationSelectionStrategy.DEFAULT,
        enableAdaptiveGeneValueMutation: Boolean = false,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo? = null
    ) {
        checkInitialized()
        Lazy.assert { this.isMutable() }

        //if impact is not able to obtain, adaptive-gene-mutation should also be disabled
        val applyShallow = shouldApplyShallowMutation(
            randomness,
            childrenToMutateSelectionStrategy,
            enableAdaptiveGeneValueMutation,
            additionalGeneMutationInfo
        )

        if (applyShallow) {
            val mutated = shallowMutate(
                randomness,
                apc,
                mwc,
                childrenToMutateSelectionStrategy,
                enableAdaptiveGeneValueMutation,
                additionalGeneMutationInfo
            )
            if (!mutated)
                throw IllegalStateException("leaf mutation is not implemented for ${this::class.java.simpleName}")
        } else {

            val mutablePhenotypeGenes = mutablePhenotypeChildren()
            Lazy.assert {
                mutablePhenotypeGenes.isNotEmpty() // otherwise shallow mutation should had been applied
                        && mutablePhenotypeGenes.none { it == this } // cannot return this gene as an internal candidate
                        //candidate internal genes must be subset of children
                        && mutablePhenotypeGenes.size <= children.size
                        && mutablePhenotypeGenes.all { children.contains(it) }
                        //everything returned should be mutable
                        && mutablePhenotypeGenes.all { it.isMutable() }
                        && mutablePhenotypeGenes.all { it.parent == this }
            }

            /*
                In hypermutation, we might mutate more than 1 gene at a time
             */
            val selected = selectSubsetToMutate(
                mutablePhenotypeGenes,
                randomness,
                mwc,
                childrenToMutateSelectionStrategy,
                additionalGeneMutationInfo
            )

            Lazy.assert { selected.isNotEmpty() }

            selected.forEach {
                beforeChildMutation(it.first)
                var mutateCounter = 0
                var valid: Boolean
                do {
                    it.first.standardMutation(
                        randomness,
                        apc,
                        mwc,
                        childrenToMutateSelectionStrategy,
                        enableAdaptiveGeneValueMutation,
                        it.second
                    )
                    mutateCounter += 1
                    valid = checkValidityAfterMutation()
                } while (!valid && mutateCounter <= 3)
                if (!valid) {
                    LoggingUtil.uniqueWarn(
                        log,
                        "the mutated value for Gene ($name with type ${this::class.java.simpleName}) cannot satisfy its `checkValidityAfterMutation` after 3 attempts"
                    )
                    if (log.isTraceEnabled)
                        log.trace("invoke GeneUtils.repairGenes")
                    GeneUtils.repairGenes(listOf(this))
                }
            }
        }

        //sync binding gene after value mutation
        syncBindingGenesBasedOnThis()
    }


    /**
     * @return a list of internal genes (direct children) that can be selected for mutation.
     * These could then be further selected based on weight-based or adaptive weight-based gene selection
     * when applying hyper-mutation.
     * Note that, if return an empty list, [shallowMutate] will be applied to mutate this gene.
     *
     * The default implementation for "simple" genes would be to return "listOf<Gene>()", ie an empty list.
     * In general, all children that are mutable will be returned, as long as they do have IMPACT on the
     * phenotype of the individual.
     * There is no point in mutating a gene that will not change the fitness.
     *
     * Note that the current gene must never be returned in this method
     *
     * What returned here is a subset (possibly not strict) of children.
     *
     * TODO add tests for invariants (eg, an easy way is to see if, after mutation, the string
     * representation of the test is changed).
     *
     */
    protected open fun mutablePhenotypeChildren(): List<Gene> {
        return children.filter { it.isMutable() }
    }


    /**
     * How we are going to use impact info on selecting the given subset of internal genes
     *
     * @param randomness
     * @param internalGenes is a set of candidates to be selected
     * @param mwc is mutation weight controller which can be used to select genes with given weights
     * @param additionalGeneMutationInfo contains impact info of [this] gene
     * @return a subset of [internalGenes] with corresponding impact info
     */
    //TODO abstract
    protected open fun adaptiveSelectSubsetToMutate(
        randomness: Randomness,
        internalGenes: List<Gene>,
        mwc: MutationWeightControl,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo
    ): List<Pair<Gene, AdditionalGeneMutationInfo?>> {
        throw IllegalStateException("adaptive gene selection is unavailable for the gene ${this::class.java.simpleName}")
    }

    /**
     * @return a subset of internal genes to apply mutations
     */
    private fun selectSubsetToMutate(
        mutablePhenotypeChildren: List<Gene>,
        randomness: Randomness,
        mwc: MutationWeightControl,
        selectionStrategy: SubsetGeneMutationSelectionStrategy,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo?
    ): List<Pair<Gene, AdditionalGeneMutationInfo?>> {
        return when (selectionStrategy) {
            SubsetGeneMutationSelectionStrategy.DEFAULT -> {
                //No hypermutation... return just 1 gene, at random
                val s = randomness.choose(mutablePhenotypeChildren)
                listOf(s to additionalGeneMutationInfo?.copyFoInnerGene(null, s))
            }

            SubsetGeneMutationSelectionStrategy.DETERMINISTIC_WEIGHT -> {
                mwc.selectSubGene(candidateGenesToMutate = mutablePhenotypeChildren, adaptiveWeight = false)
                    .map { it to additionalGeneMutationInfo?.copyFoInnerGene(null, it) }
            }

            SubsetGeneMutationSelectionStrategy.ADAPTIVE_WEIGHT -> {
                additionalGeneMutationInfo
                    ?: throw IllegalArgumentException("additionalGeneSelectionInfo should not be null")
                if (additionalGeneMutationInfo.impact == null)
                //if no impact info, still apply hypermutation
                    selectSubsetToMutate(
                        mutablePhenotypeChildren,
                        randomness,
                        mwc,
                        SubsetGeneMutationSelectionStrategy.DETERMINISTIC_WEIGHT,
                        additionalGeneMutationInfo
                    )
                else
                    adaptiveSelectSubsetToMutate(randomness, mutablePhenotypeChildren, mwc, additionalGeneMutationInfo)
            }
        }.also {
            if (it.isEmpty())
                throw IllegalStateException("with $selectionStrategy strategy and ${mutablePhenotypeChildren.size} candidates, none is selected to mutate")
            if (it.any { a -> a.second?.impact?.validate(a.first) == false })
                throw IllegalStateException(
                    "mismatched impact for gene ${
                        it.filter { a -> a.second?.impact?.validate(a.first) == false }
                            .map { "${it.first}:${it.second}" }.joinToString(",")
                    }"
                )
        }
    }


    /**
     * mutate the current gene (and NONE of its children directly, if any) if there is no need to apply selection,
     * i.e., when [mutablePhenotypeChildren] is empty.
     * Note though that this method might add/remove children
     *
     * @return whether the mutation was successful
     */
    protected open fun shallowMutate(
        randomness: Randomness,
        apc: AdaptiveParameterControl,
        mwc: MutationWeightControl,
        selectionStrategy: SubsetGeneMutationSelectionStrategy,
        enableAdaptiveGeneMutation: Boolean,
        additionalGeneMutationInfo: AdditionalGeneMutationInfo?
    ): Boolean {

        return false
    }

    /**
     * Return the value as a printable string.
     * Once printed, it would be equivalent to the actual value, eg
     *
     * 1 -> "1" -> printed as 1
     *
     * "foo" -> "\"foo\"" -> printed as "foo"
     *
     * @param previousGenes previous genes which are necessary to look at
     * to determine the actual value of this gene
     * @param mode some genes could be printed in different ways, like an
     * object printed as JSON or XML
     * @param targetFormat different target formats may have different rules
     * regarding what characters need to be escaped (e.g. the $ char in Kotlin)
     * If the [targetFormat] is set to null, no characters are escaped.
     */
    abstract fun getValueAsPrintableString(
        previousGenes: List<Gene> = listOf(),
        mode: GeneUtils.EscapeMode? = null,
        targetFormat: OutputFormat? = null,
        /**
         * Generic boolean, used for extra info, if needed.
         *
         * This was introduced mainly to deal with the printing of objects in GraphQL.
         * Specify if the name of object should be printed or not, or just directly the
         * object {} definition, ie,
         * foo {...}
         * vs
         * {...}
         */
        extraCheck: Boolean = false
    ): String


    open fun getValueAsRawString() = getValueAsPrintableString(targetFormat = null)
    /*
    Note: above, null target format means that no characters are escaped.
     */


    /**
     * If this gene represents a variable, then return its name.
     */
    open fun getVariableName() = name

    /**
     * Genes might have other genes inside (eg, think of array).
     * But these are only the ones in "child-parent" hierarchy.
     * There might be cases like "template" genes inside, those will NOT be returned.
     *
     * @param excludePredicate is used to configure which genes you do not want to show genes inside.
     *      For instance, an excludePredicate is {gene : Gene -> (gene is TimeGene)}, then when flatView of a Gene including TimeGene,
     *      the genes inside e.g., hour: IntegerGene will be not viewed, but TimeGene will be viewed.
     * @return a recursive list of all nested genes, "this" included
     */
    fun flatView(excludePredicate: (Gene) -> Boolean = { false }): List<Gene> {
        return if (excludePredicate(this)) listOf(this) else
            listOf(this).plus(children.flatMap { g -> g.flatView(excludePredicate) })
    }

    /**
     * Get references to ALL genes (and not just top ones) in the individual this gene belongs to.
     * If not mounted in an individual, return an empty list
     */
    fun getAllGenesInIndividual(): List<Gene> {
        return getAllTopGenesInIndividual().flatMap { it.flatView() }
    }

    fun getAllTopGenesInIndividual(): List<Gene> {
        val root = getRoot()
        if (root !is Individual) {
            return listOf()
        }

        return root.seeTopGenes()
    }

    /**
     * Genes might contain a value that is also stored
     * in another gene of the same type.
     *
     * If the type of [other] is different, this method might throw an [IllegalArgumentException]
     *
     * TODO refactor, in which type-check is done here
     *
     * FIXME do we really need to throw an exception???
     * issue is that even if [other] is of right type, it's internal genes might not match,
     * eg, look at ChoiceGene
     *
     * FIXME if not of same type, should have check of phenotype representation?
     *       or should rather split functionality in 2 distinct functions, one with type-check and one without?
     */
    abstract fun containsSameValueAs(other: Gene): Boolean

    /**
     * Safely checks whether [other] has the same runtime gene type (and optionally the same [name])
     * before delegating to [containsSameValueAs], returning `false` on mismatches instead of throwing.
     */
    fun hasSameValueWithTypeCheck(other: Gene, checkName: Boolean = true): Boolean =
        (!checkName || name == other.name) &&
            this::class.java == other::class.java &&
            containsSameValueAs(other)


    /**
     * evaluate whether `this` and [gene] belong to one evolution during search
     */
    open fun possiblySame(gene: Gene): Boolean = gene.name == name && gene::class == this::class


    //========================= handing binding genes ===================================

    //TODO make sure all public methods keep the gene in a valid state.
    //TODO go through all these methods

    /**
     * rebuild the binding relationship of [this] gene based on [copiedGene] which exists in [copiedIndividual]
     */
    fun rebuildBindingWithTemplate(newIndividual: Individual, copiedIndividual: Individual, copiedGene: Gene) {
        if (bindingGenes.isNotEmpty())
            throw IllegalArgumentException("gene ($name) has been rebuilt")

        val list = copiedGene.bindingGenes.map { g ->
            newIndividual.findGene(copiedIndividual, g)
                ?: throw IllegalArgumentException("cannot find the gene (${g.name}) in the copiedIndividual")
        }

        bindingGenes.addAll(list)
        Lazy.assert { !bindingGenes.contains(this) }
    }

    /**
     * sync [bindingGenes] based on [this]
     */
    fun syncBindingGenesBasedOnThis(all: MutableSet<Gene> = mutableSetOf()) {
        if (bindingGenes.isEmpty()){
            return
        }
        all.add(this)
        bindingGenes.filterNot { all.contains(it) }.forEach { b ->
            all.add(b)
            if (!b.copyValueFrom(this)) {
                LoggingUtil.uniqueWarn(log, "fail to bind the gene (${b.name} with the type ${b::class.java.simpleName})" +
                            " based on this gene (${this.name} with ${this::class.java.simpleName})")
            }
            b.syncBindingGenesBasedOnThis(all)
        }

        children.filterNot { all.contains(it) }.forEach {
            it.syncBindingGenesBasedOnThis(all)
        }
    }

    /**
     * get all binding genes of [this], transitively,
     * as well as for any internal gene which is bound
     *
     * TODO this is not necessary if transitive relations have been sync,
     * because could use bindingGenes directly
     */
    private fun computeTransitiveBindingGenes(all: MutableSet<Gene>) {
        val root = getRoot()
        val allBindingGene = bindingGenes.plus(
            if (root is Individual) root.seeFullTreeGenes().filter { r ->
                r != this && r.bindingGenes.contains(this)
            }
            else emptyList()
        )
        if (allBindingGene.isEmpty()) {
            return
        }
        all.add(this) //adding current

        allBindingGene.filterNot { all.contains(it) }
            //all other genes that are bound to this and are NOT in all
            .forEach { b ->
                all.add(b)
                b.computeTransitiveBindingGenes(all)
            }
        /*
            TODO if [this] is bound, can any of its children be bound??? likely not
         */
//        children.filterNot { all.contains(it) }.forEach { it.computeTransitiveBindingGenes(all) }
    }

    /**
     * compute transitive BindingGenes of this gene in an individual
     */
    private fun computeTransitiveBindingGenes() {
        val all = mutableSetOf<Gene>()
        computeTransitiveBindingGenes(all)
        all.remove(this)
        resetBinding(all)
    }

    /**
     * compute transitive BindingGenes of this gene and composed children genes in an individual
     */
    fun computeAllTransitiveBindingGenes() {
        computeTransitiveBindingGenes()
        children.forEach(Gene::computeTransitiveBindingGenes)
    }

    /**
     * remove [this] from its binding genes, and also make
     * sure that any children will lose their bindings
     *
     * For example, if [this] is an Object K with no binding, but
     * with two fields X and Y that are bound, all genes we lose their
     * binding to X and Y
     *
     * TODO possibly rename, see next TODO
     */
    fun removeThisFromItsBindingGenes() {
//        val all = mutableSetOf<Gene>()
//
//        //TODO can we remove a gene that is not in sync? if not, we can look at bindingGenes directly
//        computeTransitiveBindingGenes(all)

        bindingGenes.forEach { b ->
            //FIXME this is a bug, removing to K, but not X and Y, isn'it?
            b.removeBindingGene(this)
        }
        //TODO should we do this???
        //bindingGenes.clear()
    }


    /**
     * @return whether [this] gene is bound with any other gene
     */
    fun isBoundGene() = bindingGenes.isNotEmpty()

    /**
     * repair the broken binding reference e.g., the binding gene is removed from the current individual
     */
    fun cleanBrokenReference(all: List<Gene>): Boolean {
        return bindingGenes.removeIf { !all.contains(it) }
    }

    /**
     * remove genes which has been removed from the root
     */
    fun cleanRemovedGenes(removed: List<Gene>): Boolean {
        return bindingGenes.removeIf { removed.contains(it) }
    }

    /**
     * @return whether [this] gene has same binding gene as [genes]
     *
     * it is useful for debugging/unit tests
     */
    fun isSameBinding(genes: Set<Gene>) = (genes.size == bindingGenes.size) && genes.containsAll(bindingGenes)

    /**
     * add [gene] as the binding gene
     */
    fun addBindingGene(gene: Gene) {
        bindingGenes.add(gene)
        Lazy.assert { !bindingGenes.contains(this) }
    }

    /**
     * remove [gene] as the binding gene
     */
    private fun removeBindingGene(gene: Gene): Boolean {
        return bindingGenes.remove(gene)
    }

    /**
     * @return whether the bindingGene is subset of the [set]
     */
    fun bindingGeneIsSubsetOf(set: List<Gene>) = set.containsAll(bindingGenes)

    /**
     * reset binding based on [genes]
     */
    fun resetBinding(genes: Set<Gene>) {
        bindingGenes.clear()
        bindingGenes.addAll(genes)
        Lazy.assert { !bindingGenes.contains(this) }
    }

    /**
     * clean bindingGenes
     */
    fun cleanBinding() {
        bindingGenes.clear()
    }

    /**
     *  A is bound with C
     *  B is bound with C
     *
     *  then A and B should be considered as Bounded
     *
     *  might Deprecated this later, once the [bindingGenes]
     *  contains all this 2 depth binding genes
     */
    fun is2DepthDirectBoundWith(gene: Gene): Boolean {
        if (isDirectBoundWith(gene)) return true

        // 2 depth binding check
        return bindingGenes.any { b ->
            b.isDirectBoundWith(gene)
        }
    }

    fun hasAnyBindingRelationship(other: Gene): Boolean {
        if (other == this) {
            return false
        }

        return other.isDirectBoundWith(this)
                || other.is2DepthDirectBoundWith(this)
                || other.isAnyParentBoundWith(this)
                || this.isAnyParentBoundWith(other)
    }

    /**
     * @return whether [this] is directly bound with [gene]
     */
    fun isDirectBoundWith(gene: Gene) = bindingGenes.contains(gene)

    /**
     * @return whether [this] parent is bound with [gene]'s parent
     */
    fun isAnyParentBoundWith(gene: Gene): Boolean {
        if ((this.parent as? Gene) != null && (gene.parent as? Gene) != null) {
            val direct = (this.parent as Gene).isDirectBoundWith(gene.parent as Gene)
            if (direct) return true
            return (this.parent as Gene).isDirectBoundWith((gene.parent as Gene))
        }
        return false
    }


    /**
     * set the value of this gene based on input [gene].
     * The type of genes can be different.
     * However, there is no check if constraints are kept satisfied.
     * So, this method should not be called directly.
     * Rather use [copyValueFrom], which internally it calls this method,
     * and then revert in case of constraint violations.
     *
     * @return whether the value is copied based on [other] successfully.
     * This is based only on the gene type.
     * _WARNING_:
     * - `true` might still leave the gene in an inconsistent state (ie violated constraints)
     * - `false` might still apply partial updates (eg, think of an objects with several fields)
     *
     * Do not call directly outside this package. Call [copyValueFrom]
     *
     * TODO unfortunately, Kotlin has major design flows that do not allow package-level and true protected-level
     * scope, like in Java :(
     * This is a case in which is much worse than Java.
     * But it could be simulated with Detekt and a rule like @PackagePrivate
     */
    abstract fun unsafeCopyValueFrom(other: Gene): Boolean


    fun forceNewTaints(){
        flatView().forEach { r ->
            if(r is TaintableGene && !r.isDependentTaint()){
                r.forceNewTaintId()
            }
        }
    }

    /**
     * Update current value of this gene, base on [other] gene.
     * If for any reason the update fails, there is not going to be any side-effects.
     * A successful update must guarantee that the gene remains valid (ie, no violated constraints).
     *
     * @return if the update was successful
     */
    fun copyValueFrom(gene: Gene): Boolean {
        return updateValueOnlyIfValid( { unsafeCopyValueFrom(gene) }, true)
    }

    /**
     * Given a string value, apply it to the current state of this gene (and possibly recursively to its children).
     * If it fails for any reason, return false.
     * This method guarantees the validity of the resulting gene, ie, changes are reverted if any constraints
     * is violated.
     */
    fun setFromStringValue(value: String, undoIfUpdateFails: Boolean = true): Boolean {
        return updateValueOnlyIfValid({ unsafeSetFromStringValue(value) }, undoIfUpdateFails)
    }

    /**
     * Given a string value, apply it to the current state of this gene (and possibly recursively to its children).
     * If it fails for any reason, return false.
     * WARNING: There is no guarantee that constraints are kept satisfied.
     * As such, should not call this method directly, but rather use [setFromStringValue]
     *
     * TODO: Refactor. do we really need to have boolean returned in this function?
     *                 ie, need to distinguish between "must" make modifications exactly as asked, and when
     *                 a "best-effort" is enough
     *
     * TODO @PackagePrivate
     */
    @Deprecated("Do not call directly outside this package. Call setFromStringValue")
    internal open fun unsafeSetFromStringValue(value: String): Boolean {
        //TODO in future this should be abstract, to force each gene to handle it.
        //few implementations can be based on AbstractParser class for Postman
        throw IllegalStateException("unsafeSetFromStringValue() is not implemented for gene ${this::class.simpleName}")
    }


    /**
     * here `valid` means that 1) [updateValue] performs correctly, ie, returns true AND 2) [isGloballyValid] is true
     *
     * @param updateValue lambda performs update of value of the gene
     * @param undoIfUpdateFails represents whether it needs to undo the value update if [updateValue] returns false
     *
     * @return if the value is updated with [updateValue]. note if for any reason the current gene was not valid,
     *         the validity of the update will not be checked.
     */
    fun updateValueOnlyIfValid(updateValue: () -> Boolean, undoIfUpdateFails: Boolean): Boolean {

        if(!undoIfUpdateFails) {
            return updateValue()
        }

        val currentlyValid = isGloballyValid()

        val current = copy()
        val ok = updateValue()

        if (!ok || (currentlyValid && !checkValidityAfterMutation())) {
            //revert back
            val success = unsafeCopyValueFrom(current)
            //reversion should always work... if fails, it is a bug
            assert(success)
            return false
        }
        return true
    }

    /**
     * Verify if this gene does have any influence on the phenotype.
     * If so, any modification in it would have no influence on fitness.
     * For example, a gene inside a deactivated OptionalGene would have no impact.
     * Typical, whether it has impact will depend on its ancestors' state.
     *
     * Note: such check is only based on _static_ information.
     * Dynamic information, which would require a test to be executed, are not considered here.
     * For example, such actions could be skipped if previous one is marked as "stopped".
     * Their genes would all be having no effect.
     * But this would not be considered here in this check.
     */
    fun staticCheckIfImpactPhenotype(): Boolean {

        if (parent == null || parent !is Gene) {
            //top genes are always impacting, as used directly
            return true
        }

        val p = parent as Gene

        if (!p.isChildUsed(this)) {
            //clearly not in use
            return false
        }

        return p.staticCheckIfImpactPhenotype()
    }

    /**
     * Try to make sure the gene will impact the phenotype
     */
    fun awakeGene(){

        if (parent == null || parent !is Gene) {
            //top genes are always impacting, as used directly
            return
        }

        val p = parent as Gene

        if(p is PhenotypeDormantGene && ! p.isChildActive(this)){
            val activated = p.tryToActivateGene(this)
            if(!activated) {
                //if we cannot activate it, there is nothing we can do,
                //and we can just stop the recursion
                return
            }
        }

        p.awakeGene()
    }

    fun isChildUsed(child: Gene): Boolean {
        verifyChild(child)

        //in most cases, it would be true.
        //only for few special genes this function would be overridden

        if(this is PhenotypeDormantGene){
            return isChildActive(child)
        }

        return true
    }

    fun verifyChild(child: Gene) {
        if (!children.contains(child)) {
            throw IllegalArgumentException("Not a child of current gene: $child - $this")
        }
    }
}
