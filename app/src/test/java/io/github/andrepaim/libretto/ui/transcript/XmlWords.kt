package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.R
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The app's own words, read from `src/main/res/values/strings*.xml` as Android would give them
 * (its escapes undone, its format arguments filled in), so that JVM tests check the real wording.
 */
object XmlWords : Words {
    private val names: Map<Int, String> by lazy {
        R.string::class.java.fields.associate { it.getInt(null) to it.name }
    }

    private val strings: Map<String, String> by lazy {
        val dir = listOf(File("src/main/res/values"), File("app/src/main/res/values")).first { it.isDirectory }
        val out = HashMap<String, String>()
        for (f in dir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty()) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                out[n.attributes.getNamedItem("name").nodeValue] = unescape(n.textContent)
            }
        }
        out
    }

    private fun unescape(s: String): String {
        var t = s.trim()
        if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) t = t.substring(1, t.length - 1)
        return t.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\@", "@")
    }

    override fun get(id: Int, vararg args: Any): String {
        val name = names[id] ?: error("no string with id $id")
        val text = strings[name] ?: error("no string $name in res/values")
        // As the app's Words do (Context.getString with arguments), the text is always formatted.
        return String.format(Locale.ROOT, text, *args)
    }
}
