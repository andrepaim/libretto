package io.github.andrepaim.libretto.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.covers.CoverArt
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.LibrettoFonts
import kotlinx.coroutines.flow.map

/** An icon of the mockups' sprite (res/drawable/ic_*.xml), tinted by the content colour. */
@Composable
fun SpriteIcon(@DrawableRes id: Int, contentDescription: String?, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color? = null) {
    if (tint == null) Icon(painterResource(id), contentDescription, modifier.size(size))
    else Icon(painterResource(id), contentDescription, modifier.size(size), tint = tint)
}

/** A 48 dp icon button. [onClick] may do nothing yet: the control is there for the layout. */
@Composable
fun IconBtn(@DrawableRes id: Int, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(contentColor = Libretto.colors.text)) {
        SpriteIcon(id, contentDescription)
    }
}

/**
 * The top bar of the mockups: 64 dp, an optional leading icon, a title with an optional line under
 * it, and actions. At the largest text the title takes two lines and the line under it is dropped.
 */
@Composable
fun TopBar(
    title: String?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    small: Boolean = false,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val large = Libretto.largeText
    Row(
        modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        navigation?.invoke()
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            if (title != null) {
                Text(
                    title,
                    style = if (small) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                    maxLines = if (large) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (subtitle != null && !large) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        actions()
    }
}

/** The test tag of every [Cover]: its fallback uses fixed typography even at large font scales. */
const val COVER_TAG = "cover"

enum class CoverSize(val width: Dp) {
    Small(48.dp), Medium(96.dp), Shelf(104.dp), Large(164.dp),
}

internal val LocalCovers = staticCompositionLocalOf<CoverArt?> { null }

/** Square like the original CD art. Keep the same footprint while loading and offline. */
@Composable
fun Cover(title: String, author: String?, recordingId: String, size: CoverSize, modifier: Modifier = Modifier, ready: Boolean = false) {
    val c = Libretto.colors
    val covers = LocalCovers.current
    // A recycled result must never show the previous recording while its own cover loads.
    val image = if (covers == null) null else key(covers, recordingId) {
        remember(covers, recordingId) {
            covers.connected.map { online -> covers.load(recordingId, online)?.asImageBitmap() }
        }.collectAsStateWithLifecycle(initialValue = null).value
    }
    val radius = if (size == CoverSize.Small) 6.dp else 8.dp
    Box(
        // Nothing for a screen reader: the title and author are said beside it.
        modifier.size(size.width).clip(RoundedCornerShape(radius)).background(c.tile(recordingId))
            .testTag(COVER_TAG).clearAndSetSemantics { },
    ) {
        if (image != null) {
            Image(image, contentDescription = null, modifier = Modifier.fillMaxSize().testTag("cover-art"))
        } else {
            LetteredCover(title, author, size)
        }
        if (ready) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp).clip(CircleShape).background(c.accentContainer),
                contentAlignment = Alignment.Center,
            ) { SpriteIcon(R.drawable.ic_check, null, size = 14.dp, tint = c.onAccentContainer) }
        }
    }
}

/** A cloth binding, fine rules and a serif title. The author's space is reserved even for long titles. */
@Composable
private fun LetteredCover(title: String, author: String?, size: CoverSize) {
    val ink = Libretto.colors.tileText
    val density = LocalDensity.current
    fun fixed(dp: Float) = with(density) { dp.dp.toSp() }
    val small = size == CoverSize.Small
    val pad = size.width * 0.09f
    val type = when (size) {
        CoverSize.Small -> 8.5f
        CoverSize.Large -> 21f
        else -> 14f
    }
    Box(Modifier.fillMaxSize().padding(start = 3.dp).border(
        width = 1.dp, color = ink.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp),
    ))
    Column(Modifier.fillMaxSize().padding(start = pad + 3.dp, end = pad, top = pad, bottom = pad)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(ink.copy(alpha = 0.65f)))
        Text(
            title, color = ink,
            style = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontWeight = FontWeight.SemiBold,
                fontSize = fixed(type), lineHeight = fixed(type * 1.12f)),
            maxLines = if (small) 3 else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(top = pad / 2),
        )
        if (!small && !author.isNullOrBlank()) {
            Text(
                author.uppercase(), color = ink,
                style = TextStyle(fontFamily = LibrettoFonts.Inter, fontWeight = FontWeight.SemiBold,
                    fontSize = fixed(type * 0.62f), letterSpacing = 0.05.em, lineHeight = fixed(type * 0.8f)),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** What the recording offers: "Read-along ready", "Audio only", or that the pack was not checked. */
@Composable
fun ReadAlongLabel(readAlong: ReadAlong, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    val ready = readAlong == ReadAlong.READY
    Row(
        modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(8.dp))
            .background(if (ready) c.accentContainer else c.s3)
            .padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val color = when (readAlong) {
            ReadAlong.READY -> c.onAccentContainer
            ReadAlong.AUDIO_ONLY -> c.muted
            ReadAlong.NOT_CHECKED -> c.error
        }
        if (ready) SpriteIcon(R.drawable.ic_check, null, size = 15.dp, tint = color)
        Text(
            stringResource(
                when (readAlong) {
                    ReadAlong.READY -> R.string.label_read_along_ready
                    ReadAlong.AUDIO_ONLY -> R.string.label_audio_only
                    ReadAlong.NOT_CHECKED -> R.string.label_not_checked
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

enum class ActionKind { Filled, Neutral }

/** A 48 dp pill button: the one filled action of a screen, or a neutral one beside it. */
@Composable
fun ActionButton(
    text: String,
    @DrawableRes icon: Int?,
    kind: ActionKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = Libretto.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        colors = when (kind) {
            ActionKind.Filled -> ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent)
            ActionKind.Neutral -> ButtonDefaults.buttonColors(containerColor = c.s3, contentColor = c.text)
        },
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            SpriteIcon(icon, null, size = 20.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Two actions side by side, or stacked at the largest text so that neither word is cut. */
@Composable
fun ActionRow(modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    if (Libretto.largeText) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content(Modifier.fillMaxWidth()) }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content(Modifier.weight(1f)) }
    }
}

/** The round play button in the text colour, as DistillPod's. */
@Composable
fun PlayButton(isPlaying: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 64.dp) {
    val c = Libretto.colors
    val label = stringResource(if (isPlaying) R.string.pause else R.string.play)
    Box(
        modifier.size(size).clip(CircleShape).background(c.text)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SpriteIcon(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play, null, size = 30.dp, tint = c.bg)
    }
}

/** Back 15 s and forward 30 s: the circular arrow with its number, as the sprite draws them. */
@Composable
fun SkipButton(forward: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(if (forward) R.string.forward_30 else R.string.back_15)
    val density = LocalDensity.current
    IconButton(onClick = onClick, modifier = modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(contentColor = Libretto.colors.text)) {
        Box(contentAlignment = Alignment.Center) {
            SpriteIcon(if (forward) R.drawable.ic_fwd30 else R.drawable.ic_back15, label)
            Text(
                if (forward) "30" else "15",
                style = TextStyle(fontFamily = LibrettoFonts.Inter, fontWeight = FontWeight.Bold, fontSize = with(density) { 8.dp.toSp() }, lineHeight = with(density) { 8.dp.toSp() }),
                modifier = Modifier.padding(top = 3.dp, start = if (forward) 0.dp else 1.dp, end = if (forward) 1.dp else 0.dp).clearAndSetSemantics { },
            )
        }
    }
}

/** A thin progress line: accent on the divider colour. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 3.dp) {
    val c = Libretto.colors
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(2.dp)).background(c.divider)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(height).background(c.accent))
    }
}

/** A plain card with a heading and a paragraph, for the states that have nothing else to show. */
@Composable
fun NoticeCard(title: String, body: String, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = c.muted)
    }
}

/** A 1 dp outline, for the labels that are drawn as a border. */
fun Modifier.outlined(color: Color, radius: Dp) = border(1.dp, color, RoundedCornerShape(radius))

/** 15 sp bold, as the mockups' shelf and section headings. */
val SectionHeading: TextStyle @Composable get() = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)

/** Small text that keeps its numbers in columns. */
val Numbers: TextStyle @Composable get() = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp)
