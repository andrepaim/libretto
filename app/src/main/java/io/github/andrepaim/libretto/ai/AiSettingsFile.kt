package io.github.andrepaim.libretto.ai

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

/**
 * What the ChatGPT connection keeps besides its tokens, in a small properties file in app storage:
 * the model the person chose (DistillPod's `selectedAiModel` setting) and the opaque installation id
 * sent as `ext_agent_host_id` (DistillPod's "installation" preference). No token is kept here.
 *
 * Every call reads or writes the disk: call it off the main thread. A write goes to a temporary
 * file, flushed, then renamed over the old one, as data/FilePositionStore does, so a kill leaves the
 * old file or the new one. A file that cannot be read gives the defaults.
 */
class AiSettingsFile(private val file: File) {
    /** The chosen model, or "" for none; the gateway falls back to the first model offered. */
    @Synchronized fun model(): String = read().getProperty(MODEL, "")

    @Synchronized fun setModel(model: String) {
        write(read().apply { setProperty(MODEL, model) })
    }

    /** Made on first use and kept; throws IOException when it cannot be kept (the sign-in then fails). */
    @Synchronized fun installationId(): String {
        val stored = read()
        stored.getProperty(INSTALLATION)?.takeIf { it.isNotBlank() }?.let { return it }
        val made = "urn:uuid:${UUID.randomUUID()}"
        write(stored.apply { setProperty(INSTALLATION, made) })
        return made
    }

    private fun read(): Properties {
        val p = Properties()
        if (!file.isFile) return p
        return try {
            file.inputStream().use { p.load(it) }
            p
        } catch (_: IOException) {
            Properties()
        } catch (_: IllegalArgumentException) {
            Properties()
        }
    }

    private fun write(p: Properties) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            p.store(out, null)
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        const val MODEL = "model"
        const val INSTALLATION = "installation"
    }
}
