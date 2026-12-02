package io.github.andrepaim.libretto

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.data.AssetPackFiles
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.PackFiles
import android.util.Log
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.companion.AppCompanion
import io.github.andrepaim.libretto.companion.CompanionPlace
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import java.io.File
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import libretto.core.AudioPlace
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.Quote
import libretto.core.SetBy
import libretto.core.TextPlace
import libretto.core.Which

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

    /** The tiny pack's two audio files, as if downloaded and checked: with them, its files are linked. */
    val tinyOnPhone = listOf(
        LocalFile("fe05bcdcdc4928012781a5f1a2a77cbb5398e106", 1_200_000),
        LocalFile("ad782ecdac770fc6eb9a62e44f90873fb97fb26b", 800_000),
    )

    /** Part 1 at 1:41 of the tiny pack, with a sentence of its text ("Each evening it burned a little brighter."). */
    fun place(withText: Boolean = true) = Position(
        recording = "90001",
        audio = AudioPlace("90001", 0, tinyOnPhone[0].sha1, 101_000),
        text = if (!withText) null else TextPlace(
            EditionVersion("126ee8e273d5f1a1fbd8d4417a5caaa338ba8c9a78c68b986cc609ac70c5f91b", "0.3.0"), 4,
            Quote("", "Each evening it burned a little brighter", ""), null,
        ),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0),
    )

    /** Where the real companion of [install] keeps its files in the app's storage; emptied by each install. */
    val companionDir: File get() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "companion-device-test")

    /**
     * A gateway that sends nothing anywhere: its answers say they are stand-ins and quote the last
     * words of the book text they were sent, so a person looking at the emulator can see that the
     * request stopped at the place. [requests] records what the app sent.
     */
    fun standInGateway(pieceDelayMs: Long = 40) = FakeGateway(pieceDelayMs = pieceDelayMs).also { it.respond = { r -> FakeGateway.standInAnswer(r.input) } }

    /**
     * With [realCompanion], the container's companion is the app's real one ([AppCompanion]) over a
     * signed-in [FakeAccount] and [gateway]; otherwise the stand-in of fake/, signed out.
     */
    fun install(
        files: PackFiles,
        position: Position? = null,
        downloadStepMs: Long = 250,
        onPhone: List<LocalFile?> = emptyList(),
        realCompanion: Boolean = false,
        gateway: FakeGateway = standInGateway(),
        /** The made-up catalog and shelf of fake/ the screens of Phase 4 are drawn from. */
        catalog: (CoroutineScope) -> Catalog = { FakeCatalog(it) },
        library: (CoroutineScope) -> Library = { FakeLibrary(it, seeded = true) },
    ): DefaultAppContainer {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val standIn: (AppContainer, CoroutineScope) -> ReadingCompanion = { c, s -> CompanionPlace.standIn(c.books, c.positions, s) }
        if (realCompanion) companionDir.deleteRecursively()
        val container = DefaultAppContainer(
            BookSource.once(files, Dispatchers.IO), scope,
            positions = InMemoryPositionStore(position),
            downloads = SimulatedDownloads(scope, stepMs = downloadStepMs, onPhone = onPhone),
            account = { if (realCompanion) FakeAccount(AccountState.SignedIn(FakeAccount.MODELS)) else FakeAccount() },
            ai = { gateway },
            companion = if (realCompanion) AppCompanion.factory(companionDir, Dispatchers.IO, report = { Log.w("Libretto", it) }) else standIn,
            catalog = catalog,
            library = library,
        )
        ApplicationProvider.getApplicationContext<LibrettoApplication>().container = container
        grantNotifications()
        return container
    }

    /**
     * Android 13+: the app asks for the notification permission the first time a download or
     * playback needs it. The tests grant it first, so that no system dialog covers the screens.
     */
    fun grantNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }
}
