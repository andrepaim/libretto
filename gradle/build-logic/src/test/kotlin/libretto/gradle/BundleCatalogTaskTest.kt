package libretto.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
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

    /**
     * A stand-in for core's BundledStore, compiled here: it writes what it was given into the store
     * and a fixed manifest, or fails with exit code 1 when the catalog says "refuse".
     */
    private fun fakeTool(): File {
        val src = tmp.newFolder("tool-src", "libretto", "core", "catalog")
        val q = "\\\""
        File(src, "BundledStore.java").writeText(
            """
            package libretto.core.catalog;
            import java.nio.file.*;
            public class BundledStore {
                public static void main(String[] args) throws Exception {
                    boolean check = args[0].equals("--check");
                    String catalog = new String(Files.readAllBytes(Paths.get(args[check ? 1 : 0])), "UTF-8");
                    if (catalog.contains("refuse")) { System.err.println("ids: the ids are not in order"); System.exit(1); }
                    if (check) System.exit(0);
                    Files.write(Paths.get(args[1]), ("store of " + catalog).getBytes("UTF-8"));
                    Files.write(Paths.get(args[2]), "{${q}kind${q}:${q}libretto-catalog-store${q}}".getBytes("UTF-8"));
                }
            }
            """.trimIndent(),
        )
        val classes = tmp.newFolder("tool-classes")
        val javac = javax.tools.ToolProvider.getSystemJavaCompiler()
        assertEquals(0, javac.run(null, null, null, "-d", classes.absolutePath, File(src, "BundledStore.java").absolutePath))
        return classes
    }

    private fun withTool() {
        val classes = fakeTool().absolutePath.replace('\\', '/')
        File(project, "build.gradle").writeText(
            "plugins { id 'libretto.bundled-catalog' }\ndependencies { librettoCatalogTool files('$classes') }\n",
        )
    }

    @Test fun withTheToolTheCatalogOfEveryRecordingBecomesItsStoreAndManifest() {
        withTool()
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").build()
        assertEquals(setOf("all.lbcat", "all.lbcat.json", "prepared.json"), out.list()!!.toSet())
        assertEquals("store of " + catalog("all"), File(out, "all.lbcat").readText())
        assertEquals("{\"kind\":\"libretto-catalog-store\"}", File(out, "all.lbcat.json").readText())
        assertEquals(catalog("prepared"), File(out, "prepared.json").readText())
        assertTrue(result.output, result.output.contains("Made the store of"))
    }

    @Test fun theJsonCanComeBesideTheStoreForTheBenchmarks() {
        withTool()
        runner("-PlibrettoCatalog=${published.absolutePath}", "-PlibrettoCatalogJson=true").build()
        assertEquals(setOf("all.lbcat", "all.lbcat.json", "all.json", "prepared.json"), out.list()!!.toSet())
        assertEquals(catalog("all"), File(out, "all.json").readText())
    }

    @Test fun aCatalogTheToolRefusesFailsTheBuildAndSaysWhy() {
        withTool()
        File(published, "one-file/catalog.json").writeText(catalog("all").replace("\"recordings\"", "\"refuse\":1,\"recordings\""))
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("ids: the ids are not in order"))
        assertTrue(out.list().orEmpty().none { it.startsWith("all.") })
    }

    @Test fun aPublishedFolderWithoutOneOfItsCatalogsFailsTheBuild() {
        // The folder "brings both"; without its catalog of every recording, the build would carry
        // only the small catalog of the prepared recordings, and Search would find almost nothing.
        File(published, "one-file/catalog.json").delete()
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("one-file/catalog.json"))
        // And the other way round.
        File(published, "one-file/catalog.json").writeText(catalog("all"))
        File(published, "prepared/catalog.json").delete()
        val other = runner("-PlibrettoCatalog=${published.absolutePath}").buildAndFail()
        assertTrue(other.output, other.output.contains("prepared/catalog.json"))
    }

    @Test fun withTheToolASmallCatalogItRefusesFailsTheBuildAndSaysWhy() {
        withTool()
        File(published, "prepared/catalog.json").writeText(catalog("prepared").replace("\"recordings\"", "\"refuse\":1,\"recordings\""))
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("ids: the ids are not in order"))
        assertTrue(out.list().orEmpty().none { it.startsWith("prepared.") })
        // The small catalog named alone is checked too.
        val alone = runner("-PlibrettoCatalog=${File(published, "prepared/catalog.json").absolutePath}").buildAndFail()
        assertTrue(alone.output, alone.output.contains("ids: the ids are not in order"))
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Ignore("issue pending: a published folder with two full catalogs passes the build check")
    @Test fun aPublishedFolderWhosePreparedCatalogIsAFullOneFailsTheBuild() {
        // A packaging mistake: the catalog of every recording copied to both places.
        withTool()
        File(published, "prepared/catalog.json").writeText(catalog("all"))
        val result = runner("-PlibrettoCatalog=${published.absolutePath}").run()
        assertTrue("the build bundled ${out.list()?.sorted()}", result.task(":bundleCatalog")?.outcome == TaskOutcome.FAILED)
        assertTrue(result.output, result.output.contains("prepared/catalog.json"))
    }
}
