package org.evomaster.e2etests.spring.openapi.v3.explicitforeignkey

import com.foo.rest.examples.spring.openapi.v3.explicitforeignkey.ExplicitForeignKeyController
import org.evomaster.core.EMConfig
import org.evomaster.core.Main
import org.evomaster.core.database.sql.SqlActionUtils
import org.evomaster.core.problem.enterprise.SampleType
import org.evomaster.core.problem.rest.data.HttpVerb
import org.evomaster.core.problem.rest.data.RestCallAction
import org.evomaster.core.problem.rest.service.fitness.AbstractRestFitness
import org.evomaster.core.problem.rest.service.sampler.AbstractRestSampler
import org.evomaster.core.search.Solution
import org.evomaster.e2etests.spring.openapi.v3.SpringTestBase
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ExplicitForeignKeyEMTest : SpringTestBase() {
    companion object {
        @BeforeAll
        @JvmStatic
        fun init() = initClass(ExplicitForeignKeyController())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun generatedTestsFollowSharedPrimaryKey(existingUser: Boolean) {
        val name = if (existingUser) "SharedKeyExistingUser" else "SharedKeyGeneratedUser"
        runTestHandlingFlakyAndCompilation(name, "org.foo.$name", 100) { args ->
            val injector = Main.init(args.toTypedArray())
            val controller = Main.checkState(injector)
            // This seeded evaluation bypasses Main.run. Start a new search explicitly so
            // the driver accepts SQL command IDs reused by the next parameterized case.
            assertTrue(remoteController.startANewSearch())
            val sampler = injector.getInstance(AbstractRestSampler::class.java)
            val call = sampler.sampleRandomAction(1.0) as RestCallAction
            val individual = sampler.createIndividual(SampleType.SEEDED, mutableListOf(call))

            // Build the chain from the extracted schema, including the transitive
            // foreignKeyToAutoIncrement flag. Only the source of the user ID changes.
            val builder = requireNotNull(sampler.sqlInsertBuilder)
            val requests = builder.getTableNames().single { it.name == "PRINT_REQUESTS" }
            val (newUser, consumer, request) = builder.createSqlInsertionAction(requests)
            val user = if (existingUser) {
                sampler.existingSqlData.single { it.table.id == newUser.table.id }
            } else newUser
            val actions = listOf(user, consumer, request)
            SqlActionUtils.repairFkForInsertions(actions)
            actions.filterNot { it.representExistingData }.forEach { it.doInitialize() }
            individual.addInitializingActions(actions)

            val evaluated = injector.getInstance(AbstractRestFitness::class.java).calculateCoverage(individual)!!
            val config = injector.getInstance(EMConfig::class.java)
            val solution = Solution(mutableListOf(evaluated), config.outputFilePrefix, config.outputFileSuffix,
                individualsDuringSeeding = emptyList(), targetsDuringSeeding = emptyList())
            val expected = if (existingUser) "existing user" else "new user"
            assertHasAtLeastOne(solution, HttpVerb.GET, 200, "/print-requests", expected)

            // Newer H2 versions can return an explicitly inserted key from getGeneratedKeys().
            // Check the emitted reference too, so a spurious mapping cannot conceal the bug.
            val code = Main.writeTests(injector, solution, controller).single().code
            val reference = if (existingUser) """.d("CONSUMER", "9")"""
                else """.r("CONSUMER", ${consumer.insertionId}L)"""
            assertTrue(code.contains(reference), "Expected $reference in $code")
        }
    }
}
