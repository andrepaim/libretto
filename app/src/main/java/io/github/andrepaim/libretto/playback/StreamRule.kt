package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.download.NetworkAccess
import java.util.Locale

/**
 * How one part of the open recording is played now. The screens get it per part in
 * `PlayerState.parts` ("On this phone", "Streaming", "Waiting for…").
 */
enum class PartPlay {
    /** Its file is on the phone: played from it, checked or not (a file whose bytes differ plays as audio only, P23). */
    ON_PHONE,

    /** Not on the phone: played straight from its address, as audio only (P21). */
    STREAMED,

    /** Not on the phone and it cannot be streamed (no address, or streaming not wired): it waits for its download. */
    WAITS_FOR_DOWNLOAD,

    /** It would stream, and the phone has no network (or Android blocks this app's): it waits for one. */
    WAITS_FOR_NETWORK,

    /** It would stream, the phone is on mobile data, and the person has not allowed mobile data for this recording. */
    WAITS_FOR_WIFI;

    val waits: Boolean get() = this != ON_PHONE && this != STREAMED
}

/** The phone's network as the streaming rule sees it. A metered Wi-Fi counts as mobile data, as for downloads. */
enum class NetworkKind { NONE, WIFI, MOBILE_DATA }

/**
 * What the network and the person allow now, for the open recording. [mobileDataAllowed] is the
 * one answer per recording that downloads ask for too (position-rules.md, confirm 13): one
 * question covers both.
 */
data class StreamConditions(val network: NetworkKind, val mobileDataAllowed: Boolean) {
    companion object {
        fun of(access: NetworkAccess?, mobileDataAllowed: Boolean): StreamConditions = StreamConditions(
            when {
                access == null || access.blocked -> NetworkKind.NONE
                access.metered -> NetworkKind.MOBILE_DATA
                else -> NetworkKind.WIFI
            },
            mobileDataAllowed,
        )
    }
}

/**
 * When a part streams. Decided per part, from what the phone has and what the network and the
 * person allow; nothing else changes the answer. In particular whether the recording is being
 * downloaded does not: a part plays from its file once that is on the phone, and is streamed
 * until then (P21, walk-through 3), whether its download is running, waiting or never started.
 *
 * | Part's file on the phone | Address | Network | Mobile data allowed | Plays |
 * |---|---|---|---|---|
 * | yes (checked or not) | any | any | any | [PartPlay.ON_PHONE] |
 * | no | none, or streaming not wired | any | any | [PartPlay.WAITS_FOR_DOWNLOAD] |
 * | no | yes | none | any | [PartPlay.WAITS_FOR_NETWORK] |
 * | no | yes | mobile data | no (not asked, or declined) | [PartPlay.WAITS_FOR_WIFI] |
 * | no | yes | mobile data | yes | [PartPlay.STREAMED] |
 * | no | yes | Wi-Fi | any | [PartPlay.STREAMED] |
 *
 * A streamed part is never linked: no highlight and no skip, because its bytes are not tied to
 * the timing map (P21; proposal section 7: only with a strong validator the app could hold the
 * stream to, which it does not today).
 */
object StreamRule {
    /** [conditions] null: streaming is not wired (the tests' and first builds' containers); nothing streams. */
    fun decide(onPhone: Boolean, address: String?, conditions: StreamConditions?): PartPlay = when {
        onPhone -> PartPlay.ON_PHONE
        address.isNullOrBlank() || conditions == null -> PartPlay.WAITS_FOR_DOWNLOAD
        conditions.network == NetworkKind.NONE -> PartPlay.WAITS_FOR_NETWORK
        conditions.network == NetworkKind.MOBILE_DATA && !conditions.mobileDataAllowed -> PartPlay.WAITS_FOR_WIFI
        else -> PartPlay.STREAMED
    }

    /** Read-along (highlight, checked skips) on a part: only from its file, and only when that file is linked. */
    fun readsAlong(play: PartPlay, linked: Boolean): Boolean = play == PartPlay.ON_PHONE && linked

    /**
     * A prepared recording's part that is being streamed is downloaded too, so that read-along can
     * start (P21, confirm 13; walk-through 3, step 1). The download keeps its own network rule:
     * on mobile data it asks once per recording. An audio-only recording is not downloaded unasked.
     */
    fun downloadsWhileStreaming(prepared: Boolean, play: PartPlay): Boolean = prepared && play == PartPlay.STREAMED
}

/** The address a part is streamed from. */
object StreamAddress {
    /**
     * [url] as LibriVox or the catalog give it, with a plain-HTTP Internet Archive address asked
     * over HTTPS (the Archive serves both; Android refuses plain HTTP to any host). Null for none.
     */
    fun of(url: String?): String? {
        val u = url?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        // Only a web address streams: anything else (file:, content:, a bare path) would be handed to
        // the player's source for files on the phone (PartSources). The part then cannot stream.
        if (!isWeb(u)) return null
        if (!u.lowercase(Locale.ROOT).startsWith("http://")) return u
        val rest = u.substring("http://".length)
        val host = rest.substringBefore('/').substringBefore(':').lowercase(Locale.ROOT)
        return if (host == "archive.org" || host.endsWith(".archive.org")) "https://$rest" else u
    }

    /** Whether [url] is an `http` or `https` address with a host. */
    fun isWeb(url: String): Boolean {
        val u = url.trim().lowercase(Locale.ROOT)
        val rest = when {
            u.startsWith("https://") -> u.removePrefix("https://")
            u.startsWith("http://") -> u.removePrefix("http://")
            else -> return false
        }
        return rest.substringBefore('/').substringBefore('?').isNotEmpty()
    }
}
