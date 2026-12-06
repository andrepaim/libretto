package libretto.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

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
 *
 * Before the pack is copied, core's `libretto.core.PackCheck` reads and validates it as the app will
 * (`PackReader`), run from the classpath of the configuration `librettoPackTool` (the app adds
 * `project(":core")` to it): a pack the app would refuse fails the build. When that configuration
 * is empty the pack is copied unchecked, as before.
 */
class BundledPackPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val root = project.rootDir
        val path = project.providers.gradleProperty(PROPERTY)
            .orElse(project.providers.environmentVariable(ENVIRONMENT))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { File(it).let { file -> if (file.isAbsolute) file else File(root, it) }.absolutePath }
        val tool = project.configurations.create(TOOL_CONFIGURATION) { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.description = "The classpath of core's PackCheck, which validates the prepared edition before it is bundled."
            c.attributes { a ->
                a.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                a.attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                a.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                a.attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, Bundling.EXTERNAL))
                a.attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, project.objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM))
            }
        }
        project.tasks.register(TASK, BundlePackTask::class.java) { task ->
            task.group = "build"
            task.description = "Copies the prepared edition named by -P$PROPERTY or $ENVIRONMENT into the app's assets."
            task.packPath.set(path)
            task.sources.from(path.map { listOf(File(it), recordingBeside(File(it))).filter(File::isFile) }.orElse(emptyList()))
            task.outputDir.set(project.layout.buildDirectory.dir("generated/libretto/pack-assets"))
            task.toolClasspath.from(tool)
        }
    }

    companion object {
        const val TASK = "bundlePack"
        const val PROPERTY = "librettoPack"
        const val ENVIRONMENT = "LIBRETTO_PACK"
        const val SUFFIX = ".edition-pack.json"
        const val TOOL_CONFIGURATION = "librettoPackTool"
        const val TOOL_MAIN = "libretto.core.PackCheck"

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

    /** Core's PackCheck and what it needs; empty to copy the pack unchecked. */
    @get:Classpath abstract val toolClasspath: ConfigurableFileCollection

    @get:Inject abstract val exec: ExecOperations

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
        val checked = !toolClasspath.isEmpty
        if (checked) check(pack)
        pack.copyTo(File(folder, pack.name))
        val recording = BundledPackPlugin.recordingBeside(pack)
        if (recording.isFile) recording.copyTo(File(folder, "recording.json"))
        logger.lifecycle((if (checked) "Checked and bundled" else "Bundled") + " the prepared edition ${pack.name}" + if (recording.isFile) " with its recording.json" else "")
    }

    /** Fails the build when core's PackReader refuses [pack], as the app would. */
    private fun check(pack: File) {
        val errors = java.io.ByteArrayOutputStream()
        val result = exec.javaexec { spec ->
            spec.classpath = toolClasspath
            spec.mainClass.set(BundledPackPlugin.TOOL_MAIN)
            spec.args(pack.absolutePath)
            spec.maxHeapSize = "1g"
            spec.errorOutput = errors
            spec.isIgnoreExitValue = true
        }
        if (result.exitValue != 0) throw GradleException("The prepared edition $pack is refused; the app would not install it:\n${errors.toString(Charsets.UTF_8)}")
    }
}
