package io.github.andrepaim.libretto.reader

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.InstalledBook
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.LocalFile
import java.io.File

/**
 * The made-up packs of the tests, installed as the app installs the bundled one:
 * - `pack/` (90001, *The Lantern*): two files, nine sentences, all timed, an intro notice in each file.
 * - `bell/` (90002, *The Bell*): a contents block and a sentence never read aloud, verse, headings
 *   of two sentences, a 3 s gap, sentences that abut, and a closing notice at the end of part 1.
 */
object TestPacks {
    fun installed(folder: String): InstalledBook {
        val dir = File(requireNotNull(javaClass.classLoader!!.getResource(folder)) { "no test resource $folder" }.toURI())
        val files = object : PackFiles {
            override fun list() = dir.list()!!.toList()
            override fun read(name: String) = File(dir, name).takeIf { it.isFile }?.readText()
        }
        val state = BundledPack.load(files)
        return (state as? BookState.Ready)?.installed ?: error("$folder is not installed: $state")
    }

    val lantern: InstalledBook by lazy { installed("pack") }
    val bell: InstalledBook by lazy { installed("bell") }

    /** What is on the phone when the first [count] files are downloaded and checked. */
    fun onPhone(book: InstalledBook, count: Int): List<LocalFile?> = book.files.take(count).map { LocalFile(it.sha1, it.sizeBytes) }

    /** The book as the rules see it with the first [linked] files on the phone. */
    fun rules(book: InstalledBook, linked: Int): RulesBook = book.rules(onPhone(book, linked))
}
