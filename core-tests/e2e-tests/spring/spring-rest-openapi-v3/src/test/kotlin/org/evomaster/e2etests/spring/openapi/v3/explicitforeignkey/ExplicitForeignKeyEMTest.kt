package org.evomaster.e2etests.spring.openapi.v3.explicitforeignkey

import com.foo.rest.examples.spring.openapi.v3.explicitforeignkey.ExplicitForeignKeyController
import org.evomaster.core.EMConfig
import org.evomaster.core.Main
import org.evomaster.core.database.sql.SqlAction
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.service.fitness.AbstractRestFitness
import org.evomaster.core.problem.rest.service.sampler.AbstractRestSampler
import org.evomaster.core.search.Solution
import org.evomaster.core.search.gene.numeric.IntegerGene
import org.evomaster.core.search.gene.sql.SqlForeignKeyGene
import org.evomaster.core.search.gene.sql.SqlPrimaryKeyGene
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class ExplicitForeignKeyEMTest : SpringTestBase() {
    companion object {
        @BeforeAll
        @JvmStatic
        fun init() = initClass(ExplicitForeignKeyController())
    }

    @Test
    fun generatedTestsReferenceTheExplicitIdentityValue() {
        runTestHandlingFlakyAndCompilation("ExplicitForeignKey", "org.foo.ExplicitForeignKey", 100) { args ->
            val injector = Main.init(args.toTypedArray())
            val controller = Main.checkState(injector)
            val sampler = injector.getInstance(AbstractRestSampler::class.java)
            val call = sampler.sampleRandomAction(1.0) as RestCallAction
            val individual = sampler.createIndividual(SampleType.SEEDED, mutableListOf(call))
            individual.addInitializingActions(explicitInsertions(sampler))

            val evaluated = injector.getInstance(AbstractRestFitness::class.java).calculateCoverage(individual)!!
            val config = injector.getInstance(EMConfig::class.java)
            val solution = Solution(mutableListOf(evaluated), config.outputFilePrefix, config.outputFileSuffix,
                individualsDuringSeeding = emptyList(), targetsDuringSeeding = emptyList())
            assertHasAtLeastOne(solution, HttpVerb.GET, 200, "/explicit-foreign-key", "linked")
            Main.writeTests(injector, solution, controller)
        }
    }

    private fun explicitInsertions(sampler: AbstractRestSampler): List<SqlAction> {
        val builder = requireNotNull(sampler.sqlInsertBuilder)
        fun table(name: String) = builder.getTable(builder.getTableNames().single { it.name == name }, false)
        val parent = table("PARENT_ROW")
        val child = table("CHILD_ROW")

        // The normal sampler omits identity values. Seed an explicit one to reproduce the replay failure.
        val pk = SqlPrimaryKeyGene("ID", parent.id, IntegerGene("ID", 9), 100L)
        val fk = SqlForeignKeyGene("PARENT_ID", 101L, parent.id, "ID", false, uniqueIdOfPrimaryKey = 100L)
        pk.doInitialize()
        fk.doInitialize()
        return listOf(
            SqlAction(parent, parent.columns, 100L, listOf(pk)),
            SqlAction(child, child.columns, 101L, listOf(fk))
        )
    }
}
