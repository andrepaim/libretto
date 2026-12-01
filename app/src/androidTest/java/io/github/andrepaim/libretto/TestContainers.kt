package io.github.andrepaim.libretto

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.data.AssetPackFiles
import io.github.andrepaim.libretto.data.AudioPlace
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.PlaceKind
import io.github.andrepaim.libretto.data.Position
import io.github.andrepaim.libretto.data.SetBy
import io.github.andrepaim.libretto.data.TextPlace
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Containers for the instrumented tests, set on the application before the activity starts. */
object TestContainers {
    /** The tiny made-up pack of src/test/resources/pack/, an asset of the test APK. */
    val tinyPack: PackFiles get() = AssetPackFiles(InstrumentationRegistry.getInstrumentation().context.assets)

    /** The pack the app itself was built with, if any (LIBRETTO_PACK). */
    val bundledPack: PackFiles get() = AssetPackFiles(InstrumentationRegistry.getInstrumentation().targetContext.assets)

    val noPack = object : PackFiles {
        override fun list() = emptyList<String>()
        override fun read(name: String): String? = null
    }

    /** Part 1 at 1:41, with the opening words of the sentence there. */
    fun place(quote: String? = "“Each evening it burned a little brighter.”") = Position(
        audio = AudioPlace(fileIndex = 0, fileSha1 = "0".repeat(40), positionMs = 101_000),
        text = quote?.let { TextPlace("0".repeat(64), "0.3.0", 4, it) },
        lastSet = PlaceKind.AUDIO,
        setBy = SetBy.LISTENING,
        setAtMillis = 0,
    )

    fun install(files: PackFiles, position: Position? = null, downloadStepMs: Long = 250): DefaultAppContainer {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val container = DefaultAppContainer(
            files, scope,
            positions = InMemoryPositionStore(position),
            downloads = SimulatedDownloads(scope, stepMs = downloadStepMs),
        )
        ApplicationProvider.getApplicationContext<LibrettoApplication>().container = container
        return container
    }
}
