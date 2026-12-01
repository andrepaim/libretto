package libretto.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Copies files into `<outputDir>/<folder>/`, replacing what an earlier run left there. The app
 * uses it to ship the repository's LICENSE and notices in its assets from the one copy at the
 * root, so the two cannot drift.
 */
abstract class BundleFilesTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val files: ConfigurableFileCollection
    @get:Input abstract val folder: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun bundle() {
        val target = File(outputDir.get().asFile, folder.get())
        target.deleteRecursively()
        check(target.mkdirs()) { "Cannot create $target" }
        files.forEach { it.copyTo(File(target, it.name)) }
    }
}
