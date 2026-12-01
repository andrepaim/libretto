package libretto.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Registers `bundlePack`, which copies one prepared edition (docs/formats.md, section 5) into a
 * folder the app adds to its assets, as `pack/<name>.edition-pack.json`. The pack is named by the
 * Gradle property `librettoPack` or, failing that, the environment variable `LIBRETTO_PACK`; a
 * relative path is read from the repository root. When the pack sits in the data layout,
 * `recordings/<id>/pack/<id>.edition-pack.json`, the recording's `recording.json` two levels up is
 * copied beside it as `pack/recording.json`: it holds the readers' names and the title LibriVox
 * gives, which the pack does not carry.
 *
 * Without a pack the folder is left empty and the build succeeds; the app then says that no book
 * is installed. Nothing is ever written outside the build directory.
 */
class BundledPackPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val root = project.rootDir
        val path = project.providers.gradleProperty(PROPERTY)
            .orElse(project.providers.environmentVariable(ENVIRONMENT))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { File(it).let { file -> if (file.isAbsolute) file else File(root, it) }.absolutePath }
        project.tasks.register(TASK, BundlePackTask::class.java) { task ->
            task.group = "build"
            task.description = "Copies the prepared edition named by -P$PROPERTY or $ENVIRONMENT into the app's assets."
            task.packPath.set(path)
            task.sources.from(path.map { listOf(File(it), recordingBeside(File(it))).filter(File::isFile) }.orElse(emptyList()))
            task.outputDir.set(project.layout.buildDirectory.dir("generated/libretto/pack-assets"))
        }
    }

    companion object {
        const val TASK = "bundlePack"
        const val PROPERTY = "librettoPack"
        const val ENVIRONMENT = "LIBRETTO_PACK"
        const val SUFFIX = ".edition-pack.json"

        /** `recordings/<id>/recording.json` for a pack at `recordings/<id>/pack/<name>`. */
        fun recordingBeside(pack: File): File = File(pack.absoluteFile.parentFile?.parentFile, "recording.json")
    }
}

abstract class BundlePackTask : DefaultTask() {
    /** The absolute path of the pack, or absent for a build without one. */
    @get:Input @get:Optional abstract val packPath: Property<String>

    /** The files that are copied, so that a changed pack is copied again. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val sources: ConfigurableFileCollection

    /** Added to the app's assets; the pack lands in its `pack/` folder. */
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun bundle() {
        val folder = File(outputDir.get().asFile, "pack")
        folder.deleteRecursively()
        check(folder.mkdirs()) { "Cannot create $folder" }
        val path = packPath.orNull
        if (path == null) {
            logger.lifecycle(
                "No prepared edition: set -P${BundledPackPlugin.PROPERTY} or ${BundledPackPlugin.ENVIRONMENT} " +
                    "to bundle one. The app will say that no book is installed."
            )
            return
        }
        val pack = File(path)
        if (!pack.isFile) throw GradleException("The prepared edition $path is not a file.")
        if (!pack.name.endsWith(BundledPackPlugin.SUFFIX)) {
            throw GradleException("The prepared edition must be a *${BundledPackPlugin.SUFFIX} file, not $path.")
        }
        pack.copyTo(File(folder, pack.name))
        val recording = BundledPackPlugin.recordingBeside(pack)
        if (recording.isFile) recording.copyTo(File(folder, "recording.json"))
        logger.lifecycle("Bundled the prepared edition ${pack.name}" + if (recording.isFile) " with its recording.json" else "")
    }
}
