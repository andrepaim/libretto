package libretto.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The `bundleCatalog` task, run in a small project of its own through Gradle TestKit. */
class BundleCatalogTaskTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var project: File
    private lateinit var published: File

    private fun catalog(selection: String, kind: String = "libretto-catalog") =
        "{\"format\":1,\"kind\":\"$kind\",\"catalog_date\":\"2026-11-30\",\"selection\":\"$selection\",\"recordings\":[]}\n"

    @Before fun setUp() {
        project = tmp.newFolder("project")
        File(project, "settings.gradle").writeText("rootProject.name = 'sample'\n")
        File(project, "build.gradle").writeText("plugins { id 'libretto.bundled-catalog' }\n")
        // The layout of data/published/<date>/.
        published = tmp.newFolder("data", "published", "2026-11-30")
        File(published, "one-file").mkdirs()
        File(published, "prepared").mkdirs()
        File(published, "split").mkdirs()
        File(published, "one-file/catalog.json").writeText(catalog("all"))
        File(published, "prepared/catalog.json").writeText(catalog("prepared"))
        File(published, "split/index.json").writeText(catalog("all", "libretto-catalog-index"))
    }

    private fun runner(vararg args: String, env: Map<String, String> = emptyMap()) = GradleRunner.create()
        .withProjectDir(project)
        .withPluginClasspath()
        .withArguments(listOf("bundleCatalog", "--stacktrace") + args)
        .withEnvironment(System.getenv().filterKeys { it != "LIBRETTO_CATALOG" } + env)

    private val out get() = File(project, "build/generated/libretto/catalog-assets/catalog")

    @Test fun withoutACatalogTheBuildSucceedsAndBundlesNothing() {
        val result = runner().build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":bundleCatalog")?.outcome)
        assertTrue(out.isDirectory)
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertTrue(result.output, result.output.contains("No catalog"))
    }

    @Test fun aPublishedFolderBringsBothCatalogs() {
        runner("-PlibrettoCatalog=${published.absolutePath}").build()
        assertEquals(setOf("all.json", "prepared.json"), out.list()!!.toSet())
        assertEquals(catalog("all"), File(out, "all.json").readText())
        assertEquals(catalog("prepared"), File(out, "prepared.json").readText())
    }

    @Test fun theEnvironmentNamesItToo() {
        runner(env = mapOf("LIBRETTO_CATALOG" to published.absolutePath)).build()
        assertEquals(setOf("all.json", "prepared.json"), out.list()!!.toSet())
    }

    @Test fun thePreparedCatalogAloneGivesABuildWithOnlyTheSmallCatalog() {
        runner("-PlibrettoCatalog=${File(published, "prepared/catalog.json").absolutePath}").build()
        assertEquals(listOf("prepared.json"), out.list()!!.toList())
    }

    @Test fun theCatalogOfEveryRecordingAloneIsBundledAsIt() {
        runner("-PlibrettoCatalog=${File(published, "one-file/catalog.json").absolutePath}").build()
        assertEquals(listOf("all.json"), out.list()!!.toList())
    }

    @Test fun anIndexIsRefusedBecauseItHasNoAudioFiles() {
        val result = runner("-PlibrettoCatalog=${File(published, "split/index.json").absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("shape 1"))
    }

    @Test fun aFileThatIsNotACatalogIsRefused() {
        val other = File(published, "report.json").apply { writeText("{\"counts\":{}}") }
        val result = runner("-PlibrettoCatalog=${other.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("not a published catalog"))
    }

    @Test fun aMissingPathFailsTheBuildAndSaysWhy() {
        val missing = File(published, "nothing")
        val result = runner("-PlibrettoCatalog=${missing.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains(missing.absolutePath))
    }

    @Test fun aBuildWithoutACatalogRemovesTheCatalogOfAnEarlierBuild() {
        runner("-PlibrettoCatalog=${published.absolutePath}").build()
        runner().build()
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    @Test fun aChangedCatalogIsCopiedAgain() {
        runner("-PlibrettoCatalog=${published.absolutePath}").build()
        File(published, "one-file/catalog.json").writeText(catalog("all").replace("2026-11-30", "2026-12-30"))
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":bundleCatalog")?.outcome)
        assertTrue(File(out, "all.json").readText().contains("2026-12-30"))
    }
}
