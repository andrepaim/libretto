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
 * Registers `bundleCatalog`, which copies a published catalog (docs/formats.md, section 15) into a
 * folder the app adds to its assets: `catalog/prepared.json` for the small catalog of the prepared
 * recordings and `catalog/all.json` for the catalog of every recording, both in shape 1. The app
 * takes them in on its first launch (docs/formats.md section 16).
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
        project.tasks.register(TASK, BundleCatalogTask::class.java) { task ->
            task.group = "build"
            task.description = "Copies the published catalog named by -P$PROPERTY or $ENVIRONMENT into the app's assets."
            task.catalogPath.set(path)
            task.sources.from(path.map { sourcesOf(File(it)) }.orElse(emptyList()))
            task.outputDir.set(project.layout.buildDirectory.dir("generated/libretto/catalog-assets"))
        }
    }

    companion object {
        const val TASK = "bundleCatalog"
        const val PROPERTY = "librettoCatalog"
        const val ENVIRONMENT = "LIBRETTO_CATALOG"

        fun sourcesOf(path: File): List<File> =
            if (path.isDirectory) listOf(File(path, "one-file/catalog.json"), File(path, "prepared/catalog.json")).filter(File::isFile)
            else listOf(path).filter(File::isFile)
    }
}

abstract class BundleCatalogTask : DefaultTask() {
    /** The absolute path of the folder or file, or absent for a build without a catalog. */
    @get:Input @get:Optional abstract val catalogPath: Property<String>

    /** The files that are copied, so that a changed catalog is copied again. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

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
        if (source.isDirectory && files.isEmpty()) throw GradleException("$path holds neither one-file/catalog.json nor prepared/catalog.json.")
        for (file in files) {
            val target = when (selectionOf(file)) {
                "all" -> "all.json"
                "prepared" -> "prepared.json"
                else -> throw GradleException("$file is not a published catalog: its selection is neither \"all\" nor \"prepared\".")
            }
            file.copyTo(File(folder, target))
            logger.lifecycle("Bundled the catalog $file as catalog/$target")
        }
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
