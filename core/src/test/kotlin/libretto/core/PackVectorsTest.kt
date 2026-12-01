package libretto.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared vectors of testdata/pack/: the same files and the same expected answers as
 * tools/tests/test_pack_vectors.py, so the app's validator and the Python one agree.
 */
class PackVectorsTest {
    private val expected: Map<String, Pair<Boolean, List<String>>> by lazy {
        val v = JsonReader.fromStream(Fixtures.packFile("expected").inputStream()).readValue() as JsonValue.Obj
        v.fields.mapValues { (_, e) ->
            e as JsonValue.Obj
            val allow = (e["allow_unreviewed"] as JsonValue.Bool).value
            val codes = (e["problems"] as JsonValue.Arr).items.map { (it as JsonValue.Str).value }
            allow to codes
        }
    }

    @Test
    fun everyVectorFileHasAnExpectedResult() {
        val names = Fixtures.packDir.listFiles()!!.filter { it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }.toSet() - "expected"
        assertEquals(names, expected.keys)
        assertTrue(expected.size >= 60)
    }

    @Test
    fun everyVectorGetsTheExpectedAnswer() {
        val wrong = mutableListOf<String>()
        for ((name, e) in expected.toSortedMap()) {
            val (allow, codes) = e
            val got = when (val r = Fixtures.readPack(name, allow)) {
                is PackResult.Valid -> emptyList()
                is PackResult.Refused -> r.problems.map { it.code }.sorted()
            }
            if (got != codes) {
                val messages = (Fixtures.readPack(name, allow) as? PackResult.Refused)?.problems?.joinToString("; ") { it.message }
                wrong += "$name: expected $codes, got $got ($messages)"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun everyRefusalHasAReasonAPersonCanRead() {
        for ((name, _) in expected) {
            val r = Fixtures.readPack(name, expected[name]!!.first)
            if (r is PackResult.Refused) for (p in r.problems) {
                assertTrue("$name: $p", p.message.length > 20 && p.message.endsWith("."))
            }
        }
    }
}
