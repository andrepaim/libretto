package libretto.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BundleFilesTaskTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun copiesTheFilesAndDropsWhatAnEarlierRunLeft() {
        val project = tmp.newFolder("project")
        File(project, "settings.gradle").writeText("rootProject.name = 'sample'\n")
        File(project, "LICENSE").writeText("licence")
        File(project, "NOTICE.md").writeText("notices")
        fun build(vararg names: String) {
            File(project, "build.gradle").writeText(
                """
                plugins { id 'libretto.bundled-pack' }
                tasks.register('bundleLicences', libretto.gradle.BundleFilesTask) {
                    files.from(${names.joinToString { "'$it'" }})
                    folder = 'licenses'
                    outputDir = layout.buildDirectory.dir('out')
                }
                """.trimIndent()
            )
            GradleRunner.create().withProjectDir(project).withPluginClasspath().withArguments("bundleLicences").build()
        }
        val out = File(project, "build/out/licenses")
        build("LICENSE", "NOTICE.md")
        assertEquals(setOf("LICENSE", "NOTICE.md"), out.list()!!.toSet())
        assertEquals("licence", File(out, "LICENSE").readText())
        build("LICENSE")
        assertEquals(setOf("LICENSE"), out.list()!!.toSet())
    }
}
