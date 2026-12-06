package libretto.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The `bundlePack` task, run in a small project of its own through Gradle TestKit. */
class BundlePackTaskTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var project: File
    private lateinit var data: File

    @Before fun setUp() {
        project = tmp.newFolder("project")
        File(project, "settings.gradle").writeText("rootProject.name = 'sample'\n")
        File(project, "build.gradle").writeText("plugins { id 'libretto.bundled-pack' }\n")
        // The layout of data/: recordings/<id>/recording.json beside recordings/<id>/pack/.
        data = tmp.newFolder("data", "recordings", "42")
        File(data, "pack").mkdirs()
    }

    private fun pack(name: String = "42.edition-pack.json", body: String = "{\"format\": 1}"): File =
        File(data, "pack/$name").apply { writeText(body) }

    private fun runner(vararg args: String, env: Map<String, String> = emptyMap()) = GradleRunner.create()
        .withProjectDir(project)
        .withPluginClasspath()
        .withArguments(listOf("bundlePack", "--stacktrace") + args)
        // TestKit passes no environment of its own when given one; keep PATH and JAVA_HOME.
        .withEnvironment(System.getenv().filterKeys { it != "LIBRETTO_PACK" } + env)

    private val out get() = File(project, "build/generated/libretto/pack-assets/pack")

    @Test fun withoutAPackTheBuildSucceedsAndBundlesNothing() {
        val result = runner().build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":bundlePack")?.outcome)
        assertTrue("the assets folder exists, so the app can look in it", out.isDirectory)
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertTrue(result.output.contains("No prepared edition"))
    }

    @Test fun aPackNamedByThePropertyIsCopiedWithItsRecording() {
        val source = pack(body = "{\"format\": 1, \"version\": 3}")
        File(data, "recording.json").writeText("{\"title\": \"Sample\"}")
        runner("-PlibrettoPack=${source.absolutePath}").build()
        assertEquals(setOf("42.edition-pack.json", "recording.json"), out.list()!!.toSet())
        assertEquals("{\"format\": 1, \"version\": 3}", File(out, "42.edition-pack.json").readText())
        assertEquals("{\"title\": \"Sample\"}", File(out, "recording.json").readText())
    }

    @Test fun aPackNamedByTheEnvironmentIsCopied() {
        val source = pack()
        runner(env = mapOf("LIBRETTO_PACK" to source.absolutePath)).build()
        assertEquals(listOf("42.edition-pack.json"), out.list()!!.toList())
    }

    @Test fun thePropertyWinsOverTheEnvironment() {
        val fromEnv = pack("1.edition-pack.json")
        val fromProperty = pack("2.edition-pack.json")
        runner("-PlibrettoPack=${fromProperty.absolutePath}", env = mapOf("LIBRETTO_PACK" to fromEnv.absolutePath)).build()
        assertEquals(listOf("2.edition-pack.json"), out.list()!!.toList())
    }

    @Test fun aBuildWithoutAPackRemovesThePackOfAnEarlierBuild() {
        val source = pack()
        runner("-PlibrettoPack=${source.absolutePath}").build()
        assertTrue(File(out, "42.edition-pack.json").isFile)
        runner().build()
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    @Test fun aChangedPackIsCopiedAgain() {
        val source = pack(body = "{\"version\": 1}")
        runner("-PlibrettoPack=${source.absolutePath}").build()
        source.writeText("{\"version\": 2}")
        val result = runner("-PlibrettoPack=${source.absolutePath}").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":bundlePack")?.outcome)
        assertEquals("{\"version\": 2}", File(out, "42.edition-pack.json").readText())
    }

    @Test fun aMissingPackFailsTheBuildAndSaysWhy() {
        val missing = File(data, "pack/nothing.edition-pack.json")
        val result = runner("-PlibrettoPack=${missing.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("is not a file"))
        assertTrue(result.output, result.output.contains(missing.absolutePath))
    }

    @Test fun aFileThatIsNotAnEditionPackIsRefused() {
        val other = File(data, "recording.json").apply { writeText("{}") }
        val result = runner("-PlibrettoPack=${other.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains(".edition-pack.json"))
        assertFalse(out.resolve("recording.json").exists())
    }

    @Test fun anEmptyEnvironmentVariableMeansNoPack() {
        runner(env = mapOf("LIBRETTO_PACK" to "")).build()
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    /**
     * A stand-in for core's PackCheck, compiled here: it refuses, with exit code 1 and a reason, a
     * pack that says "refuse", and says which pack it was given.
     */
    private fun withTool() {
        val src = tmp.newFolder("tool-src", "libretto", "core")
        File(src, "PackCheck.java").writeText(
            """
            package libretto.core;
            import java.nio.file.*;
            public class PackCheck {
                public static void main(String[] args) throws Exception {
                    String pack = new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8");
                    if (pack.contains("refuse")) { System.err.println("sentence_unknown: the timing was made for another edition"); System.exit(1); }
                    System.out.println("checked " + args[0]);
                }
            }
            """.trimIndent(),
        )
        val classes = tmp.newFolder("tool-classes")
        val javac = javax.tools.ToolProvider.getSystemJavaCompiler()
        assertEquals(0, javac.run(null, null, null, "-d", classes.absolutePath, File(src, "PackCheck.java").absolutePath))
        val path = classes.absolutePath.replace('\\', '/')
        File(project, "build.gradle").writeText("plugins { id 'libretto.bundled-pack' }\ndependencies { librettoPackTool files('$path') }\n")
    }

    @Test fun withTheToolAPackItRefusesFailsTheBuildAndSaysWhy() {
        withTool()
        val source = pack(body = "{\"format\": 1, \"refuse\": true}")
        File(data, "recording.json").writeText("{}")
        val result = runner("-PlibrettoPack=${source.absolutePath}").buildAndFail()
        assertTrue(result.output, result.output.contains("sentence_unknown: the timing was made for another edition"))
        assertEquals(emptyList<String>(), out.list().orEmpty().toList())
    }

    @Test fun withTheToolAPackItAcceptsIsCopied() {
        withTool()
        val source = pack(body = "{\"format\": 1}")
        val result = runner("-PlibrettoPack=${source.absolutePath}").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":bundlePack")?.outcome)
        assertEquals(listOf("42.edition-pack.json"), out.list()!!.toList())
        assertTrue(result.output, result.output.contains("Checked and bundled"))
    }
}
