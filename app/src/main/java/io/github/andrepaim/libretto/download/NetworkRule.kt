package io.github.andrepaim.libretto.download

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** The phone's default network as Android reports it: [metered] is mobile data (or a metered Wi-Fi). */
data class NetworkAccess(val blocked: Boolean, val metered: Boolean, val wifi: Boolean = !metered) {
    /** An unlimited cellular plan is still cellular. Only alter the download policy, never streaming. */
    fun forDownload(wifiOnly: Boolean): NetworkAccess = if (wifiOnly && !wifi) copy(metered = true) else this
}

/** What starting a download comes to on the network the phone has now. */
enum class NetworkDecision {
    /** Download now. */
    GO,

    /** On mobile data, and the person has not answered for this book yet: the UI asks once (confirm 13). */
    ASK_MOBILE_DATA,

    /** On mobile data, and the person said not to use it for this book: the download waits for Wi-Fi. */
    WAIT_FOR_WIFI,

    /** No network, or Android blocks this app's: the download waits for one. */
    WAIT_FOR_NETWORK,
}

/** The person's answer to "download this book on mobile data?", per book. */
enum class MobileDataAnswer { UNASKED, ALLOWED, DECLINED }

/**
 * docs/position-rules.md, confirm 13: on Wi-Fi a download goes ahead by itself; on mobile data the
 * app asks once per book and keeps the answer.
 */
object NetworkRule {
    fun decide(access: NetworkAccess?, answer: MobileDataAnswer): NetworkDecision = when {
        access == null || access.blocked -> NetworkDecision.WAIT_FOR_NETWORK
        !access.metered -> NetworkDecision.GO
        answer == MobileDataAnswer.ALLOWED -> NetworkDecision.GO
        answer == MobileDataAnswer.DECLINED -> NetworkDecision.WAIT_FOR_WIFI
        else -> NetworkDecision.ASK_MOBILE_DATA
    }

    /** Until the person allows mobile data for the book, a background download keeps to unmetered networks. */
    fun unmeteredOnly(answer: MobileDataAnswer): Boolean = answer != MobileDataAnswer.ALLOWED
}

/**
 * The answers kept in a small properties file, by LibriVox id. They survive deleting the book's
 * audio (the question is about the book, not the files). Read once, then kept in memory.
 */
class MobileDataAnswers(private val file: File) {
    private var answers: MutableMap<String, MobileDataAnswer>? = null

    @Synchronized
    operator fun get(librivoxId: String): MobileDataAnswer = loaded()[librivoxId] ?: MobileDataAnswer.UNASKED

    /** Stores [answer]; throws [java.io.IOException] when it cannot, and then nothing changes, in memory either. */
    @Synchronized
    operator fun set(librivoxId: String, answer: MobileDataAnswer) {
        val all = HashMap(loaded())
        all[librivoxId] = answer
        val p = Properties()
        all.forEach { (k, v) -> p[k] = v.name }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { p.store(it, null) }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        answers = all
    }

    private fun loaded(): MutableMap<String, MobileDataAnswer> = answers ?: HashMap<String, MobileDataAnswer>().also { out ->
        if (file.isFile) {
            val p = Properties()
            runCatching { file.inputStream().use { p.load(it) } }
            for (name in p.stringPropertyNames()) {
                val answer = runCatching { MobileDataAnswer.valueOf(p.getProperty(name).trim()) }.getOrNull() ?: continue
                out[name] = answer
            }
        }
        answers = out
    }
}
