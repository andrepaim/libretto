package libretto.core.catalog

import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.JsonWriter

/** A recording written back as the catalog's JSON (docs/formats.md section 15), for a store that keeps it so. */
object CatalogJson {
    fun recording(r: CatalogRecording): String {
        val w = JsonWriter().beginObject()
        w.name("id").value(r.id)
        w.name("title").value(r.title)
        w.name("sort_title").value(r.sortTitle)
        w.name("authors"); people(w, r.authors)
        w.name("translators"); people(w, r.translators)
        w.name("language").value(r.language)
        w.name("readers").beginArray()
        for (x in r.readers) w.beginObject().name("id").value(x.id).name("name").value(x.name).endObject()
        w.endArray()
        w.name("one_reader").value(r.oneReader)
        w.name("seconds").value(r.seconds)
        w.name("file_count").value(r.fileCount)
        w.name("missing_files").value(r.missingFiles)
        r.files?.let { files ->
            w.name("files").beginArray()
            for (f in files) {
                w.beginObject().name("title").value(f.title).name("seconds").value(f.seconds)
                w.name("readers").beginArray()
                f.readers.forEach { w.value(it) }
                w.endArray()
                if (f.name != null) w.name("name").value(f.name) else w.name("url").value(f.url)
                w.name("size"); if (f.size == null) w.nullValue() else w.value(f.size)
                w.name("sha1").value(f.sha1)
                w.endObject()
            }
            w.endArray()
        }
        w.name("genres").beginArray()
        r.genres.forEach { w.value(it) }
        w.endArray()
        w.name("description").value(r.description)
        w.name("ia_identifier").value(r.iaIdentifier)
        w.name("downloads"); if (r.downloads == null) w.nullValue() else w.value(r.downloads)
        w.name("downloads_month"); if (r.downloadsMonth == null) w.nullValue() else w.value(r.downloadsMonth)
        w.name("rank").value(r.rank)
        w.name("work").value(r.work)
        w.name("text_source")
        val t = r.textSource
        if (t == null) w.nullValue() else {
            w.beginObject().name("url").value(t.url).name("kind").value(t.kind.value).name("gutenberg_id")
            if (t.gutenbergId == null) w.nullValue() else w.value(t.gutenbergId)
            w.endObject()
        }
        w.name("offers").beginObject().name("read_along").value(r.offers.readAlong).name("transcript").value(r.offers.transcript)
            .name("text").value(r.offers.text).endObject()
        w.name("librivox_url").value(r.librivoxUrl)
        return w.endObject().toString()
    }

    private fun people(w: JsonWriter, people: List<Person>) {
        w.beginArray()
        for (p in people) {
            w.beginObject()
            w.name("id"); if (p.id == null) w.nullValue() else w.value(p.id)
            w.name("first_name").value(p.firstName).name("last_name").value(p.lastName)
            w.name("born").value(p.born).name("died").value(p.died)
            w.name("death_year"); if (p.deathYear == null) w.nullValue() else w.value(p.deathYear)
            w.endObject()
        }
        w.endArray()
    }

    fun header(h: CatalogHeader): String {
        val w = JsonWriter().beginObject()
        w.name("format").value(1)
        w.name("kind").value(h.shape.kind)
        w.name("catalog_date").value(h.catalogDate)
        w.name("copy_sha256").value(h.copySha256)
        w.name("downloads_read_at").value(h.downloadsReadAt)
        w.name("tool").beginObject().name("name").value(h.toolName).name("version").value(h.toolVersion).endObject()
        w.name("selection").value(h.selection.value)
        w.name("rights").beginObject().name("rule").value(h.rights.rule)
        h.rights.termYears?.let { w.name("term_years").value(it) }
        h.rights.year?.let { w.name("year").value(it) }
        w.endObject()
        w.name("left_out").beginObject().name("no_audio").value(h.leftOutNoAudio).name("rights").value(h.leftOutRights).endObject()
        w.name("recordings").value(h.recordings)
        return w.endObject().toString()
    }

    /** A header [header] wrote, read back; a [RuntimeException] when it is not one. */
    internal fun readHeader(json: String): CatalogHeader = readHeader(JsonReader.fromString(json).readValue() as JsonValue.Obj)

    internal fun readHeader(o: JsonValue.Obj): CatalogHeader {
        require(CatalogReader.isDate((o["catalog_date"] as JsonValue.Str).value)) { "catalog_date is not a date" }
        fun s(name: String, from: JsonValue.Obj = o) = (from[name] as JsonValue.Str).value
        fun i(name: String, from: JsonValue.Obj = o) = (from[name] as JsonValue.Num).long.toInt()
        val tool = o["tool"] as JsonValue.Obj
        val rights = o["rights"] as JsonValue.Obj
        val left = o["left_out"] as JsonValue.Obj
        return CatalogHeader(
            CatalogShape.entries.first { it.kind == s("kind") }, s("catalog_date"), s("copy_sha256"), s("downloads_read_at"),
            s("name", tool), s("version", tool), Selection.entries.first { it.value == s("selection") },
            RightsRule(s("rule", rights), (rights["term_years"] as? JsonValue.Num)?.long?.toInt(), (rights["year"] as? JsonValue.Num)?.long?.toInt()),
            i("no_audio", left), i("rights", left), i("recordings"),
        )
    }
}
