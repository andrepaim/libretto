package io.github.andrepaim.libretto.ui.components

import androidx.annotation.DrawableRes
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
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
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.LibrettoFonts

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

/** The test tag of every [Cover]: its type is fixed and clips a long title on purpose, as a printed cover would. */
const val COVER_TAG = "cover"

enum class CoverSize(val width: Dp, val height: Dp) {
    /** The mini player. */
    Small(48.dp, 68.dp),

    /** The Continue card and the book page. */
    Medium(96.dp, 136.dp),

    /** Home's shelf. */
    Shelf(104.dp, 148.dp),

    /** The player. */
    Large(164.dp, 232.dp),
}

/**
 * A typographic cover: the title in the reading serif and the author in capitals on a tile of the
 * palette. Its type does not grow with the phone's font size, as a printed cover would not.
 */
@Composable
fun Cover(title: String, author: String?, tile: Color, size: CoverSize, modifier: Modifier = Modifier, ready: Boolean = false) {
    val c = Libretto.colors
    val density = LocalDensity.current
    fun fixed(dp: Float) = with(density) { dp.dp.toSp() }
    val (pad, titleSize, authorSize, radius) = when (size) {
        CoverSize.Small -> listOf(5f, 8.5f, 0f, 6f)
        CoverSize.Medium, CoverSize.Shelf -> listOf(10f, 14f, 9.5f, 8f)
        CoverSize.Large -> listOf(18f, 26f, 12f, 16f)
    }
    Box(
        // Nothing for a screen reader: the title and author are said beside it. Tagged for the large-text checks.
        modifier.size(size.width, size.height).clip(RoundedCornerShape(radius.dp)).background(tile).testTag(COVER_TAG).clearAndSetSemantics { },
    ) {
        Box(Modifier.padding(horizontal = pad.dp).padding(top = (pad * 0.8f).dp).fillMaxWidth().height(1.dp).alpha(0.5f).background(c.tileText))
        Column(Modifier.padding(start = pad.dp, end = pad.dp, top = (pad * 1.2f + 6).dp, bottom = pad.dp).fillMaxWidth(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(
                title,
                color = c.tileText,
                style = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontWeight = FontWeight.SemiBold, fontSize = fixed(titleSize), lineHeight = fixed(titleSize * 1.12f)),
                maxLines = if (size == CoverSize.Small) 2 else 4,
                overflow = TextOverflow.Clip,
            )
        }
        if (author != null && authorSize > 0f) {
            Text(
                author.uppercase(),
                color = c.tileText,
                style = TextStyle(fontFamily = LibrettoFonts.Inter, fontWeight = FontWeight.SemiBold, fontSize = fixed(authorSize), letterSpacing = 0.05.em, lineHeight = fixed(authorSize * 1.25f)),
                maxLines = 2,
                modifier = Modifier.align(Alignment.BottomStart).padding(pad.dp),
            )
        }
        if (ready) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp).clip(CircleShape).background(c.accentContainer),
                contentAlignment = Alignment.Center,
            ) { SpriteIcon(R.drawable.ic_check, null, size = 14.dp, tint = c.onAccentContainer) }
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
