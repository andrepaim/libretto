@file:OptIn(ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.library

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.SectionHeading
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.outlined
import io.github.andrepaim.libretto.ui.nav.Screen
import io.github.andrepaim.libretto.ui.theme.Libretto

// The parts the catalog's and the shelf's screens share, in the mockups' visual language
// (design/mockups/assets/libretto.css: .label, .row, .tile, .shelf-head, .navbar).

/** One label of a recording (`.label.ready`, `.text`, `.transcript`, `.audio`). */
@Composable
fun OfferLabel(label: Label, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    val shape = RoundedCornerShape(8.dp)
    val (icon, color, base) = when (label) {
        Label.READ_ALONG_READY -> Triple(R.drawable.ic_check, c.onAccentContainer, modifier.clip(shape).background(c.accentContainer))
        Label.TEXT_AVAILABLE -> Triple(R.drawable.ic_book, c.text, modifier.outlined(c.outline, 8.dp))
        Label.TRANSCRIPT -> Triple(R.drawable.ic_wave, c.text, modifier.clip(shape).background(c.s3))
        Label.AUDIO_ONLY -> Triple(R.drawable.ic_headphones, c.muted, modifier.outlined(c.divider, 8.dp))
    }
    Row(
        base.heightIn(min = 26.dp).padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp).testTag("label-${label.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SpriteIcon(icon, null, size = 15.dp, tint = color)
        Text(LibraryWords.label(label), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** A recording's or a work's labels, wrapping at the largest text instead of cutting a word. */
@Composable
fun OfferLabels(labels: List<Label>, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (l in labels) OfferLabel(l)
    }
}

@Composable
fun WorkCover(work: WorkSummary, size: CoverSize, modifier: Modifier = Modifier, mark: Boolean = false) {
    Cover(work.title, work.authorShort ?: work.author, Libretto.colors.tile(work.coverKey), size, modifier, ready = mark && work.offers.readAlong)
}

/** A search result (`.row`): the cover, the title, "Dostoevsky · 2 recordings · from 1 h 24 min" and the labels. */
@Composable
fun ResultRow(work: WorkSummary, onClick: () -> Unit, modifier: Modifier = Modifier, fresh: Boolean = false) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("result-${work.id}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WorkCover(work, CoverSize.Small)
        Column(Modifier.weight(1f)) {
            Text(work.title, style = MaterialTheme.typography.titleSmall)
            Text(LibraryWords.resultLine(work), style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted)
            if (work.availableIds.isNotEmpty()) {
                Text(if (fresh) "New · Read-along available" else "Read-along available",
                    style = MaterialTheme.typography.labelMedium, color = Libretto.colors.accent, modifier = Modifier.padding(top = 4.dp))
            }
            if (work.availableIds.isEmpty() || work.offers.readAlong) OfferLabels(work.offers.labels, Modifier.padding(top = 6.dp))
        }
    }
}

/** A shelf's heading with its "See all" (`.shelf-head`). */
@Composable
fun ShelfHead(title: String, onSeeAll: (() -> Unit)?, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 20.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = SectionHeading, modifier = Modifier.weight(1f).padding(vertical = 13.dp))
        if (onSeeAll != null) {
            val label = stringResource(R.string.see_all_of, title)
            Box(
                Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                    .semantics { contentDescription = label }
                    .clickable(role = Role.Button, onClick = onSeeAll).padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(stringResource(R.string.see_all), style = MaterialTheme.typography.labelLarge, color = c.accent)
            }
        }
    }
}

/** A tile of a Home shelf (`.tile`): the cover with its tick, the title on two lines, the author or the length. */
@Composable
fun WorkTile(work: WorkSummary, kind: ShelfKind, onClick: () -> Unit, modifier: Modifier = Modifier, fresh: Boolean = false) {
    val c = Libretto.colors
    val ready = if (work.offers.readAlong) stringResource(R.string.cover_ready) else null
    Column(
        modifier.width(CoverSize.Shelf.width).clickable(role = Role.Button, onClick = onClick)
            .semantics { if (ready != null) contentDescription = listOfNotNull(work.title, LibraryWords.tileLine(kind, work), ready).joinToString(", ") }
            .testTag("tile-${work.id}"),
    ) {
        Box {
            WorkCover(work, CoverSize.Shelf, mark = true)
            if (fresh) NewBadge(Modifier.padding(5.dp))
        }
        Text(work.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        LibraryWords.tileLine(kind, work)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
    }
}

/** At the largest text a tile cannot hold a word of a title: the work becomes a row, as Home's shelf did. */
@Composable
fun WorkLine(work: WorkSummary, kind: ShelfKind, onClick: () -> Unit, modifier: Modifier = Modifier, fresh: Boolean = false) {
    val c = Libretto.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp).testTag("tile-${work.id}"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        WorkCover(work, CoverSize.Small, mark = true)
        Column(Modifier.weight(1f)) {
            Text(work.title, style = MaterialTheme.typography.labelLarge)
            LibraryWords.tileLine(kind, work)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
            if (fresh) NewBadge()
            if (work.offers.readAlong) OfferLabels(listOf(Label.READ_ALONG_READY), Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun NewBadge(modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Text("New", style = MaterialTheme.typography.labelMedium, color = c.onAccent,
        modifier = modifier.background(c.accent, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 3.dp))
}

private data class Tab(val screen: Screen, val label: Int, @DrawableRes val icon: Int)

private val TABS = listOf(
    Tab(Screen.Home, R.string.nav_home, R.drawable.ic_home),
    Tab(Screen.Search, R.string.nav_search, R.drawable.ic_search),
    Tab(Screen.MyBooks, R.string.nav_my_books, R.drawable.ic_books),
)

/** The navigation bar (`.navbar`): Home, Search, My books, the current one in a pill. */
@Composable
fun NavBar(current: Screen, onTab: (Screen) -> Unit, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Row(
        modifier.fillMaxWidth().background(c.s1).navigationBarsPadding().padding(top = 10.dp, bottom = 12.dp).testTag("nav-bar"),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        for (tab in TABS) {
            val on = tab.screen == current
            Column(
                Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                    .semantics { selected = on }
                    .clickable(role = Role.Tab) { onTab(tab.screen) }
                    .testTag("nav-${tab.screen.name}"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.size(64.dp, 32.dp).clip(RoundedCornerShape(16.dp)).background(if (on) c.accentContainer else c.s1),
                    contentAlignment = Alignment.Center,
                ) { SpriteIcon(tab.icon, null, tint = if (on) c.onAccentContainer else c.muted) }
                Text(
                    stringResource(tab.label),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (on) c.text else c.muted,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
