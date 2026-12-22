package io.github.andrepaim.libretto

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import io.github.andrepaim.libretto.data.BookPacks
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.PackStore
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.work.RecordingAction
import io.github.andrepaim.libretto.ui.work.RecordingRow
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkPrimary
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class ReadAlongUpdateTest {
    @get:Rule val ui = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test fun updateRequestsOnlyTextAndDisappearsWhenCurrent() = runBlocking<Unit> {
        val files = TestContainers.tinyPack
        val info = RecordingInfo.of((BundledPack.load(files) as BookState.Ready).installed!!)
        var data = requireNotNull(files.read("90001.edition-pack.json")).encodeToByteArray()
        val store = PackStore(folder.root) { name, _, out ->
            if (name == "index.json") {
                val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
                out.write("""{"format":1,"books":[{"id":90001,"size":${data.size},"sha256":"$sha"}]}""".encodeToByteArray())
            } else out.write(data)
        }
        store.refresh()
        store.install(info)
        data += "\n".encodeToByteArray()
        store.refresh()
        val packs = BookPacks(store, this)
        val offers = Offers(readAlong = true)
        val work = WorkSummary("work", info.title, null, null, "en", 1, 60000, 60000, offers)
        val recording = RecordingSummary(info.id, work.id, info.readers, 60000, 2, 1000, offers)
        val row = RecordingRow(recording, null, true, offers.labels, null, listOf(RecordingAction.DOWNLOAD))
        val state = WorkUiState.Ready(WorkDetail(work, null, null, listOf(recording)), listOf(row), emptyList(), WorkPrimary.PLAY)
        var requested: String? = null
        val actions = WorkActions(onDownloadPack = { requested = it })
        ui.setContent { LibrettoTheme { WorkScreen(state, actions, packs = packs) } }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("update-90001"))
        ui.onNodeWithTag("complete-90001").assertDoesNotExist()
        ui.onNodeWithText("Update read-along").assertIsDisplayed().performClick()
        assertEquals(info.id, requested)
        store.install(info)
        ui.onNodeWithTag("update-90001").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("work-read"))
    }
}
