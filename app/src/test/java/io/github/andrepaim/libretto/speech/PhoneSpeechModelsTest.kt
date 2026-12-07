package io.github.andrepaim.libretto.speech

import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.Politeness
import io.github.andrepaim.libretto.download.TestArchive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import libretto.core.Checksums
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** The models on the phone, against a local stand-in for the model server; nothing reaches the network. */
class PhoneSpeechModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: TestArchive
    private val bytes = Random(7).nextBytes(200_000)
    private val other = Random(8).nextBytes(200_000)
    private val model = SpeechModel("tiny", "Tiny", bytes.size.toLong(), Checksums.sha256Hex(bytes))
    private val base = SpeechModel("base", "Base", 1000, Checksums.sha256Hex(ByteArray(1000)))
    private var hashed = 0

    @Before
    fun setUp() {
        server = TestArchive()
        server.put("/models/ggml-tiny.bin", bytes, etag = "\"m1\"")
    }

    @After
    fun tearDown() = server.close()

    private fun models(root: File = File(tmp.root, "speech")) = PhoneSpeechModels(
        root,
        FileTransfer(LibrettoHttp.client("9.9.9-test"), Politeness(), sleep = {}),
        address = server.url("/models/"),
        models = listOf(model, base),
        sha256 = { f -> hashed++; f.inputStream().use { Checksums.digest(it, Checksums.SHA256).hex } },
    )

    private inline fun fails(kind: SpeechModelFailure.Kind, block: () -> Unit) {
        try {
            block()
        } catch (e: SpeechModelFailure) {
            assertEquals(e.toString(), kind, e.kind)
            return
        }
        fail("expected $kind")
    }

    @Test
    fun `the default models are DistillPod's two, at its address`() {
        assertEquals(listOf("tiny", "base"), SpeechModel.ALL.map { it.id })
        assertEquals(77_691_713L, SpeechModel.TINY.bytes)
        assertEquals("be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21", SpeechModel.TINY.sha256)
        assertEquals(147_951_465L, SpeechModel.BASE.bytes)
        assertEquals("60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe", SpeechModel.BASE.sha256)
        assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/", SpeechModel.DEFAULT_ADDRESS)
        assertEquals("ggml-base.bin", SpeechModel.BASE.fileName)
        assertEquals(SpeechModel.BASE, SpeechModel.byId("base"))
        assertNull(SpeechModel.byId("large"))
    }

    @Test
    fun `nothing on the phone is absent, and the file has its place`() = runBlocking {
        val m = models()
        assertEquals(SpeechModelState.Absent, m.state(model))
        assertNull(m.ready(model))
        assertEquals(File(tmp.root, "speech/models/000-ggml-tiny.bin"), m.file(model))
        assertEquals(0, server.requests.size)
    }

    @Test
    fun `a download is checked and named by the app, not the person`() = runBlocking {
        val m = models()
        val seen = mutableListOf<Long>()
        val f = m.download(model) { seen += it }
        assertArrayEquals(bytes, f.readBytes())
        assertEquals(SpeechModelState.Present(f), m.state(model))
        assertEquals(f, m.ready(model))
        assertEquals(bytes.size.toLong(), seen.last())
        val request = server.requests.single()
        assertEquals("/models/ggml-tiny.bin", request.path)
        assertEquals("Libretto/9.9.9-test (Android)", request.getHeader("User-Agent"))
    }

    @Test
    fun `a download whose file cannot be read back for its check fails as storage`() = runBlocking {
        val m = PhoneSpeechModels(
            File(tmp.root, "speech"),
            FileTransfer(LibrettoHttp.client("9.9.9-test"), Politeness(), sleep = {}),
            address = server.url("/models/"),
            models = listOf(model, base),
            sha256 = { throw java.io.IOException("I/O error") },
        )
        fails(SpeechModelFailure.Kind.STORAGE) { m.download(model) }
    }

    @Test
    fun `a model already there is not fetched again`() = runBlocking {
        val m = models()
        m.download(model)
        m.download(model)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a broken connection is resumed from the partial file`() = runBlocking {
        server.dropOnce += "/models/ggml-tiny.bin"
        val f = models().download(model)
        assertArrayEquals(bytes, f.readBytes())
        assertTrue(server.requests.size >= 2)
        assertTrue(server.requests.last().getHeader("Range")!!.startsWith("bytes="))
        assertEquals("\"m1\"", server.requests.last().getHeader("If-Range"))
    }

    @Test
    fun `a broken connection is not tried again on a network the model may not use`() = runBlocking {
        // Issue #90: the retry asks the network rule itself, whatever the network callback says.
        server.dropOnce += "/models/ggml-tiny.bin"
        val m = models()
        fails(SpeechModelFailure.Kind.NETWORK) { m.download(model, mayGoOn = { false }) }
        assertEquals("no retry on that network", 1, server.requests.size)
        assertTrue("the partial file is kept", m.state(model) is SpeechModelState.Partial)
        // Back on a network it may use: it goes on from the partial file.
        assertArrayEquals(bytes, m.download(model, mayGoOn = { true }).readBytes())
        assertTrue(server.requests.last().getHeader("Range")!!.startsWith("bytes="))
    }

    @Test
    fun `a download stopped half-way is kept and resumed by a later start`() = runBlocking {
        server.slow += "/models/ggml-tiny.bin"
        val first = models()
        val job = async(Dispatchers.IO) { first.download(model) }
        withTimeout(10_000) {
            while ((first.state(model) as? SpeechModelState.Partial)?.bytes.let { it == null || it < 20_000 }) delay(20)
        }
        job.cancelAndJoin()
        val partial = first.state(model) as SpeechModelState.Partial
        assertTrue(partial.bytes in 20_000 until bytes.size)
        server.slow.clear()
        // A new instance, as after the app was killed.
        val f = models().download(model)
        assertArrayEquals(bytes, f.readBytes())
        val resumed = server.requests.last().getHeader("Range")!!
        assertTrue(resumed, resumed.removePrefix("bytes=").removeSuffix("-").toLong() >= partial.bytes)
    }

    @Test
    fun `bytes of the right size that are not the model are deleted`() = runBlocking {
        server.put("/models/ggml-tiny.bin", other)
        val m = models()
        fails(SpeechModelFailure.Kind.NOT_THE_MODEL) { m.download(model) }
        assertEquals(SpeechModelState.Absent, m.state(model))
        assertFalse(m.file(model).exists())
    }

    @Test
    fun `bytes of another size are not the model`() = runBlocking {
        server.put("/models/ggml-tiny.bin", bytes.copyOf(1000))
        val m = models()
        fails(SpeechModelFailure.Kind.NOT_THE_MODEL) { m.download(model) }
        assertEquals(SpeechModelState.Absent, m.state(model))
    }

    @Test
    fun `a missing file on the server is unavailable`() = runBlocking {
        fails(SpeechModelFailure.Kind.UNAVAILABLE) { models().download(base) }
    }

    @Test
    fun `a busy server fails after its waits, and can be tried again`() = runBlocking {
        repeat(10) { server.scripted += okhttp3.mockwebserver.MockResponse().setResponseCode(503) }
        val m = models()
        try {
            m.download(model)
            fail("expected a failure")
        } catch (e: SpeechModelFailure) {
            assertEquals(SpeechModelFailure.Kind.BUSY, e.kind)
            assertTrue(e.retryable)
        }
    }

    @Test
    fun `no room for the model says so`() = runBlocking {
        val m = PhoneSpeechModels(
            File(tmp.root, "speech"), FileTransfer(LibrettoHttp.client("t"), Politeness(), sleep = {}, usableSpace = { 10 }),
            address = server.url("/models/"), models = listOf(model), usableSpace = { 10 },
        )
        fails(SpeechModelFailure.Kind.NO_SPACE) { m.download(model) }
        val source = File(tmp.root, "copy.bin").apply { writeBytes(bytes) }
        fails(SpeechModelFailure.Kind.NO_SPACE) { m.takeIn(model, source) }
    }

    @Test
    fun `a checked model is not read again until it changes`() = runBlocking {
        val m = models()
        val f = m.download(model)
        val after = hashed
        repeat(3) { assertTrue(m.state(model) is SpeechModelState.Present) }
        assertTrue(models().state(model) is SpeechModelState.Present)
        assertEquals("vouched for by the record", after, hashed)
        // The same size, other bytes, a new modification time: read again and found out.
        f.writeBytes(other)
        f.setLastModified(f.lastModified() + 5_000)
        val state = m.state(model)
        assertTrue(state.toString(), state is SpeechModelState.Damaged)
        assertEquals(after + 1, hashed)
        assertNull(m.ready(model))
    }

    @Test
    fun `a file of the wrong size is damaged without being read`() = runBlocking {
        val m = models()
        m.file(model).apply { parentFile.mkdirs(); writeBytes(bytes.copyOf(10)) }
        assertTrue(m.state(model) is SpeechModelState.Damaged)
        assertEquals(0, hashed)
    }

    @Test
    fun `a damaged file is replaced by a new download`() = runBlocking {
        val m = models()
        m.file(model).apply { parentFile.mkdirs(); writeBytes(other) }
        assertTrue(m.state(model) is SpeechModelState.Damaged)
        val f = m.download(model)
        assertArrayEquals(bytes, f.readBytes())
    }

    @Test
    fun `a model is taken in from a file and checked`() = runBlocking {
        val source = File(tmp.root, "ggml-tiny.bin").apply { writeBytes(bytes) }
        val m = models()
        val seen = mutableListOf<Long>()
        val f = m.takeIn(model, source) { seen += it }
        assertArrayEquals(bytes, f.readBytes())
        assertTrue(source.isFile)
        assertEquals(bytes.size.toLong(), seen.last())
        assertEquals(SpeechModelState.Present(f), m.state(model))
        assertEquals(0, server.requests.size)
    }

    @Test
    fun `a file that is not the model is refused and leaves the model there`() = runBlocking {
        val m = models()
        val f = m.takeIn(model, File(tmp.root, "good.bin").apply { writeBytes(bytes) })
        fails(SpeechModelFailure.Kind.NOT_THE_MODEL) { m.takeIn(model, File(tmp.root, "bad.bin").apply { writeBytes(other) }) }
        fails(SpeechModelFailure.Kind.NOT_THE_MODEL) { m.takeIn(model, File(tmp.root, "short.bin").apply { writeBytes(bytes.copyOf(5)) }) }
        fails(SpeechModelFailure.Kind.STORAGE) { m.takeIn(model, File(tmp.root, "missing.bin")) }
        assertArrayEquals(bytes, f.readBytes())
        assertEquals(SpeechModelState.Present(f), m.state(model))
        assertEquals(listOf("000-ggml-tiny.bin", PhoneSpeechModels.CHECKED), f.parentFile.list()!!.filter { !it.startsWith(".") && it != "verified.tsv" }.sorted())
    }

    @Test
    fun `delete removes the model, a partial download and the record`() = runBlocking {
        val m = models()
        val f = m.download(model)
        m.delete(model)
        assertFalse(f.exists())
        assertEquals(SpeechModelState.Absent, m.state(model))
        assertFalse(File(f.parentFile, PhoneSpeechModels.CHECKED).readText().contains("tiny="))

        server.slow += "/models/ggml-tiny.bin"
        val job = async(Dispatchers.IO) { m.download(model) }
        withTimeout(10_000) { while (m.state(model) !is SpeechModelState.Partial) delay(20) }
        job.cancelAndJoin()
        m.delete(model)
        assertEquals(SpeechModelState.Absent, m.state(model))
        assertEquals(emptyList<String>(), f.parentFile.list()!!.filter { it.contains("tiny") })
    }
}
