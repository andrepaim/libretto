package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class BookPacksTest {
    @get:Rule val folder = TemporaryFolder()
    private fun resource(name: String) = javaClass.getResource("/pack/$name")!!.readBytes()
    private val bytes = resource("90001.edition-pack.json")
    private val info = RecordingInfo.of((BundledPack.load(object : PackFiles {
        override fun list() = listOf("90001.edition-pack.json")
        override fun read(name: String) = resource(name).decodeToString()
    }) as BookState.Ready).installed!!).copy(prepared = false)

    private fun index(data: ByteArray, id: Int = 90001): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        return """{"format":1,"books":[{"id":$id,"size":${data.size},"sha256":"$sha"}]}""".encodeToByteArray()
    }

    private var manifest = index(bytes)
    private var body = bytes
    private fun store() = PackStore(folder.root) { name, _, sink ->
        sink.write(if (name == "index.json") manifest else body)
    }

    @Test fun updatingPreparedRecordingReplacesOnlyVerifiedTextAndSurvivesRestart() = runBlocking {
        val s = store()
        s.refresh()
        s.install(info)
        body = bytes.decodeToString().replaceFirst("\"version\": 1", "\"version\": 2").encodeToByteArray()
        manifest = index(body)
        s.refresh()
        val packs = BookPacks(s, this)
        var activated: BookState.Ready? = null
        packs.download(info.id, { info.copy(prepared = true) }) { activated = it }
        packs.status.first { it[info.id] != PackStatus.DOWNLOADING }
        assertEquals(2, activated?.installed?.pack?.version)
        assertEquals(2, store().load(info)?.installed?.pack?.version)
        assertEquals(1, folder.root.listFiles()!!.count { it.name.endsWith(BundledPack.SUFFIX) })
    }

    @Test fun matchingBundleNeedsNoDownloadAndFailedUpdateLeavesItAvailable() = runBlocking {
        val bundle = BookSource { BundledPack.load(object : PackFiles {
            override fun list() = listOf("90001.edition-pack.json")
            override fun read(name: String) = resource(name).decodeToString()
        }) }
        val s = PackStore(folder.root, bundle) { name, _, sink ->
            sink.write(if (name == "index.json") manifest else body)
        }
        s.refresh()
        val original = s.copies.value.getValue(info.id)
        val offer = s.offers.value.getValue(info.id)
        assertFalse(offer.canInstallOver(original))
        assertTrue(offer.canInstallOver(null))
        assertTrue(s.local.value.isEmpty())
        val replacement = bytes + "\n".encodeToByteArray()
        manifest = index(replacement)
        s.refresh()
        val update = s.offers.value.getValue(info.id)
        assertTrue(update.canInstallOver(original))
        assertFalse(update.copy(preview = true).canInstallOver(original))
        assertTrue(update.copy(preview = true).canInstallOver(original.copy(preview = true)))
        assertTrue(runCatching { s.install(info) }.isFailure)
        assertEquals(original, s.copies.value[info.id])
        body = replacement
        s.install(info)
        assertFalse(update.canInstallOver(s.copies.value[info.id]))
        val offline = store()
        offline.scan()
        assertEquals(update.sha256, offline.copies.value[info.id]?.sha256)
        folder.root.resolve(update.name).appendText("damaged")
        assertNull(s.load(info))
        assertEquals(original, s.copies.value[info.id])
    }

    @Test fun manualRefreshBypassesIntervalAndRetainsLastSuccessOnError() = runBlocking {
        val s = store()
        val packs = BookPacks(s, this)
        val settings = io.github.andrepaim.libretto.fake.InMemorySettings()
        settings.setAutoRefresh(false)
        packs.refresh(settings)!!.join()
        assertTrue(s.offers.value.isEmpty())
        packs.refresh(settings, manual = true)!!.join()
        assertEquals(SyncStatus.CURRENT, packs.sync.value)
        val last = packs.lastSync.value
        assertTrue(last > 0)
        manifest = "broken".encodeToByteArray()
        settings.setAutoRefresh(true)
        packs.refresh(settings)?.join()
        assertEquals(SyncStatus.CURRENT, packs.sync.value)
        packs.refresh(settings, manual = true)!!.join()
        assertEquals(SyncStatus.FAILED, packs.sync.value)
        assertEquals(last, packs.lastSync.value)
        assertTrue(s.offers.value.containsKey(info.id))
        val offline = store()
        offline.scan()
        assertEquals(last, offline.lastSync.value)
    }

    @Test fun verifiedInstallSurvivesRestartAndBadReplacement() = runBlocking {
        val first = store()
        first.refresh()
        first.install(info)
        assertEquals(setOf(info.id), first.local.value)
        val next = store()
        next.scan()
        assertEquals(info.id, next.load(info)!!.book.librivoxId)
        assertEquals(info.parts.first().url, next.load(info)!!.book.files.first().url)
        manifest = index(bytes + 1.toByte())
        next.refresh()
        body = bytes.reversedArray()
        assertTrue(runCatching { next.install(info) }.isFailure)
        assertNotNull(next.load(info))
        assertTrue(next.offers.value.getValue(info.id).canInstallOver(next.copies.value[info.id]))
        manifest = "broken".encodeToByteArray()
        assertTrue(runCatching { next.refresh() }.isFailure)
        assertNotNull(next.offers.value[info.id])
    }

    @Test fun releaseRedirectAndTheLastGoodIndexWorkWithoutNetworkOnRestart() = runBlocking {
        val server = io.github.andrepaim.libretto.download.TestArchive()
        try {
            val client = io.github.andrepaim.libretto.download.LibrettoHttp.client("test")
            val s = PackStore(folder.root, fetch = githubAssets(client, server.url("/")))
            server.put("/index.json", manifest, etag = null)
            s.refresh()
            val name = s.offers.value.getValue(info.id).name
            server.redirect["/$name"] = "/storage"
            server.put("/storage", body, etag = null)
            s.install(info)
            assertEquals(listOf("/index.json", "/$name", "/storage"), server.requests.map { it.path })
            val next = PackStore(folder.root) { _, _, _ -> error("offline") }
            next.scan()
            assertEquals(s.offers.value, next.offers.value)
            assertEquals(info.id, next.load(info)?.book?.librivoxId)
            folder.root.resolve(name).appendText("corrupt")
            val damaged = store()
            damaged.scan()
            assertTrue(damaged.local.value.isEmpty())
            assertNull(damaged.load(info))
        } finally {
            server.close()
        }
    }

    @Test fun rejectsWrongDigestPartialWrongRecordingAndUnreviewed() = runBlocking {
        val s = store()
        s.refresh()
        for (bad in listOf(bytes.reversedArray(), bytes.copyOf(50), bytes + 1.toByte())) {
            body = bad
            assertTrue(runCatching { s.install(info) }.isFailure)
        }
        body = bytes
        assertTrue(runCatching { s.install(info.copy(parts = info.parts.reversed())) }.isFailure)
        manifest = index(bytes, 42)
        s.refresh()
        assertTrue(runCatching { s.install(info.copy(id = "42")) }.isFailure)
        body = bytes.decodeToString().replace("\"reviewed\": true", "\"reviewed\": false").encodeToByteArray()
        manifest = index(body)
        s.refresh()
        assertTrue(runCatching { s.install(info) }.isFailure)
        assertNull(s.load(info))
        assertTrue(s.local.value.isEmpty())
    }

    @Test fun onlyAnExplicitPreviewCanInstallUnreviewedAndReopenOffline() = runBlocking {
        fun preview(data: ByteArray) = index(data).decodeToString()
            .replace("\"books\":", "\"books\":[],\"previews\":").encodeToByteArray()
        val header = bytes.decodeToString().substringBefore("\"review\":")
        val review = """"review":{"reviewed":false,"checklist":null,"reviewed_at":null,"minutes":null,
            "problems":["No check was done: there is no review record for this timing file."],
            "verdict":null,"record_sha256":null,"refused_skips":[],"restored":[]}}"""
        val unchecked = header.replace(Regex(""""skips":\s*\[[^]]*]"""), """"skips":[]""") + review
        val s = store()
        body = unchecked.encodeToByteArray()
        manifest = index(body)
        s.refresh()
        assertTrue(runCatching { s.install(info) }.isFailure)
        for (bad in listOf(header + review, unchecked.replace("\"verdict\":null", "\"verdict\":\"rejected\""),
            unchecked.replace("\"matched\"", "\"partly_matched\""), bytes.decodeToString())) {
            body = bad.encodeToByteArray()
            manifest = preview(body)
            s.refresh()
            assertTrue(runCatching { s.install(info) }.isFailure)
        }
        body = unchecked.encodeToByteArray()
        manifest = preview(body)
        s.refresh()
        assertTrue(s.offers.value.getValue(info.id).name.endsWith(".preview.edition-pack.json"))
        assertEquals(ReadAlong.NOT_CHECKED, s.install(info).book.readAlong)
        val offline = PackStore(folder.root) { _, _, _ -> error("offline") }
        offline.scan()
        assertEquals(ReadAlong.NOT_CHECKED, offline.load(info)!!.book.readAlong)
    }
}
