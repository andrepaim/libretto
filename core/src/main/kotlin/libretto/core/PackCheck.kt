package libretto.core

import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

/**
 * The build's check of a prepared edition (gradle/build-logic, `bundlePack`): reads and validates
 * the pack with [PackReader] as the app does when it installs it (reviewed packs only), so that a
 * pack the app would refuse fails the build instead of reaching the phone.
 */
object PackCheck {
    /** 0 when the pack is valid, 1 when it is refused or cannot be read, 2 on wrong arguments. */
    fun run(args: Array<String>): Int {
        if (args.size != 1) {
            System.err.println("usage: PackCheck <name.edition-pack.json>")
            return 2
        }
        val pack = File(args[0])
        val r = try {
            pack.inputStream().buffered(1 shl 16).use { PackReader.read(it) }
        } catch (e: IOException) {
            System.err.println("$pack: ${e.message}")
            return 1
        }
        if (r is PackResult.Refused) {
            System.err.println("$pack is refused:")
            for (p in r.problems.take(20)) System.err.println("  ${p.code}: ${p.message}")
            if (r.problems.size > 20) System.err.println("  and ${r.problems.size - 20} more")
            return 1
        }
        return 0
    }

    @JvmStatic fun main(args: Array<String>) {
        exitProcess(run(args))
    }
}
