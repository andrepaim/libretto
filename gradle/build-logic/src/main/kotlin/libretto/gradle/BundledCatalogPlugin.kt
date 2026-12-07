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
 * Registers `bundleCatalog`, which puts a published catalog (docs/formats.md, section 15) into a
 * folder the app adds to its assets: `catalog/prepared.json` for the small catalog of the prepared
 * recordings, and the catalog of every recording as the phone's own compact store made here, on the
 * desktop, `catalog/all.lbcat` with its manifest `catalog/all.lbcat.json` (docs/formats.md section
 * 16, "Made beforehand"). The app takes them in on its first launch: the store by copying and
 * verifying it, in seconds, where reading and indexing the 105 MB JSON took many minutes.
 *
 * The store is made by core's `libretto.core.catalog.BundledStore`, run from the classpath of the
 * configuration `librettoCatalogTool` (the app adds `project(":core")` to it). When that
 * configuration is empty the catalog of every recording is copied as `catalog/all.json`, as before.
 * `-PlibrettoCatalogJson=true` (or `LIBRETTO_CATALOG_JSON=true`) copies it as JSON beside the store,
 * for the device benchmarks of a take-in from JSON; the app takes the store when it has both.
 *
 * The catalog is named by the Gradle property `librettoCatalog` or, failing that, the environment
 * variable `LIBRETTO_CATALOG`; a relative path is read from the repository root. It is either a
 * published folder `published/<date>/`, which brings both, or one catalog file, which brings that
 * one: `prepared/catalog.json` gives a build with only the small catalog. Without either the folder
 * is left empty and the build succeeds; the app then has no catalog. Nothing is ever written
 * outside the build directory.
 */
class BundledCatalogPlugin : Plugin<Project> {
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
            c.description = "The classpath of core's BundledStore, which makes the compact store of the catalog of every recording."
            c.attributes { a ->
                a.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                a.attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category::class.java, Category.LIBRARY))
                a.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements::class.java, LibraryElements.JAR))
                a.attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling::class.java, Bundling.EXTERNAL))
                a.attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, project.objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM))
            }
        }
        project.tasks.register(TASK, BundleCatalogTask::class.java) { task ->
            task.group = "build"
            task.description = "Copies the published catalog named by -P$PROPERTY or $ENVIRONMENT into the app's assets."
            task.catalogPath.set(path)
            task.sources.from(path.map { sourcesOf(File(it)) }.orElse(emptyList()))
            task.outputDir.set(project.layout.buildDirectory.dir("generated/libretto/catalog-assets"))
            task.toolClasspath.from(tool)
            task.alsoJson.set(
                project.providers.gradleProperty(JSON_PROPERTY).orElse(project.providers.environmentVariable(JSON_ENVIRONMENT))
                    .map { it.trim() == "true" }.orElse(false),
            )
        }
    }

    companion object {
        const val TASK = "bundleCatalog"
        const val PROPERTY = "librettoCatalog"
        const val ENVIRONMENT = "LIBRETTO_CATALOG"
        const val JSON_PROPERTY = "librettoCatalogJson"
        const val JSON_ENVIRONMENT = "LIBRETTO_CATALOG_JSON"
        const val TOOL_CONFIGURATION = "librettoCatalogTool"
        const val TOOL_MAIN = "libretto.core.catalog.BundledStore"

        /** The two catalogs of a published folder. */
        val SELECTIONS = listOf("one-file/catalog.json", "prepared/catalog.json")

        fun sourcesOf(path: File): List<File> =
            if (path.isDirectory) SELECTIONS.map { File(path, it) }.filter(File::isFile)
            else listOf(path).filter(File::isFile)
    }
}

abstract class BundleCatalogTask : DefaultTask() {
    /** The absolute path of the folder or file, or absent for a build without a catalog. */
    @get:Input @get:Optional abstract val catalogPath: Property<String>

    /** The files that are copied, so that a changed catalog is copied again. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    /** Core's BundledStore and what it needs; empty to copy the catalog of every recording as JSON. */
    @get:Classpath abstract val toolClasspath: ConfigurableFileCollection

    @get:Inject abstract val exec: ExecOperations

    /** Also copy the catalog of every recording as JSON beside its store. */
    @get:Input abstract val alsoJson: Property<Boolean>

    @TaskAction fun bundle() {
        val folder = File(outputDir.get().asFile, "catalog")
        folder.deleteRecursively()
        check(folder.mkdirs()) { "Cannot create $folder" }
        val path = catalogPath.orNull
        if (path == null) {
            logger.lifecycle(
                "No catalog: set -P${BundledCatalogPlugin.PROPERTY} or ${BundledCatalogPlugin.ENVIRONMENT} to a published " +
                    "folder or catalog file to bundle one. The app will have no catalog.",
            )
            return
        }
        val source = File(path)
        if (!source.exists()) throw GradleException("The catalog $path does not exist.")
        val files = BundledCatalogPlugin.sourcesOf(source)
        if (source.isDirectory) {
            // A published folder brings both catalogs: a build without one of them would have no
            // full search, or no catalog at its first launch, and nothing would say why.
            val missing = BundledCatalogPlugin.SELECTIONS.filter { !File(source, it).isFile }
            if (missing.isNotEmpty()) throw GradleException("$path is a published folder without ${missing.joinToString(" and ")}: it must hold both catalogs. Name one catalog file to bundle that one alone.")
        }
        for (file in files) {
            val selection = selectionOf(file)
            if (source.isDirectory) {
                // In a published folder each place holds its own catalog: a copy of one in the
                // other's place would leave the build without that one.
                val name = file.relativeTo(source).invariantSeparatorsPath
                val expected = if (name == BundledCatalogPlugin.SELECTIONS[0]) "all" else "prepared"
                if (selection != expected) throw GradleException("$path is a published folder whose $name declares the selection \"$selection\": it must hold the catalog of selection \"$expected\".")
            }
            val target = when (selection) {
                "all" -> "all.json"
                "prepared" -> "prepared.json"
                else -> throw GradleException("$file is not a published catalog: its selection is neither \"all\" nor \"prepared\".")
            }
            if (target == "all.json" && !toolClasspath.isEmpty) {
                makeStore(file, File(folder, "all.lbcat"), File(folder, "all.lbcat.json"))
                if (!alsoJson.get()) continue
            }
            // The store above is made by core's reader, which refuses what the app would refuse;
            // the small catalog is copied as JSON, so the same reader checks it first.
            if (target == "prepared.json" && !toolClasspath.isEmpty) check(file)
            file.copyTo(File(folder, target))
            logger.lifecycle("Bundled the catalog $file as catalog/$target")
        }
    }

    /** Fails the build when core's CatalogReader refuses [catalog] (`BundledStore --check`). */
    private fun check(catalog: File) {
        val errors = java.io.ByteArrayOutputStream()
        val result = exec.javaexec { spec ->
            spec.classpath = toolClasspath
            spec.mainClass.set(BundledCatalogPlugin.TOOL_MAIN)
            spec.args("--check", catalog.absolutePath)
            spec.errorOutput = errors
            spec.isIgnoreExitValue = true
        }
        if (result.exitValue != 0) throw GradleException("The catalog $catalog is refused:\n${errors.toString(Charsets.UTF_8)}")
    }

    private fun makeStore(catalog: File, store: File, manifest: File) {
        val errors = java.io.ByteArrayOutputStream()
        val started = System.nanoTime()
        val result = exec.javaexec { spec ->
            spec.classpath = toolClasspath
            spec.mainClass.set(BundledCatalogPlugin.TOOL_MAIN)
            spec.args(catalog.absolutePath, store.absolutePath, manifest.absolutePath)
            spec.maxHeapSize = "2g"
            spec.errorOutput = errors
            spec.isIgnoreExitValue = true
        }
        if (result.exitValue != 0) {
            store.delete(); manifest.delete()
            throw GradleException("The store of $catalog could not be made:\n${errors.toString(Charsets.UTF_8)}")
        }
        val seconds = (System.nanoTime() - started) / 1e9
        logger.lifecycle("Made the store of $catalog as catalog/${store.name} (${store.length()} bytes, %.1f s) with catalog/${manifest.name}".format(seconds))
    }

    /**
     * The `selection` of a catalog file, from the fields the builder writes before its recordings.
     * Only shape 1 is bundled: an index lacks the audio files, which the app needs to play.
     */
    private fun selectionOf(file: File): String? {
        val head = file.inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            val n = input.read(bytes).coerceAtLeast(0)
            String(bytes, 0, n, Charsets.UTF_8)
        }
        val before = head.substringBefore("\"recordings\"")
        val kind = Regex("\"kind\"\\s*:\\s*\"([^\"]*)\"").find(before)?.groupValues?.get(1)
        if (kind == "libretto-catalog-index") throw GradleException("$file is an index (shape 2): only a catalog in shape 1, with its audio files, can be bundled.")
        if (kind != "libretto-catalog") return null
        return Regex("\"selection\"\\s*:\\s*\"([^\"]*)\"").find(before)?.groupValues?.get(1)
    }
}
