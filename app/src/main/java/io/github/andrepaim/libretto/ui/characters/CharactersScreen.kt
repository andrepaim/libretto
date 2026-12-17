package io.github.andrepaim.libretto.ui.characters

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.ReadingType
import libretto.core.companion.BookCharacter

@Composable
internal fun CharactersScreen(title: String?, onBack: () -> Unit) {
    val c = Libretto.colors
    val characters = LocalCharacters.current
    val people = characters?.index?.people.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(people, query) {
        val q = query.trim()
        if (q.isEmpty()) people else people.filter { person ->
            person.name.contains(q, ignoreCase = true) || person.aliases.any { it.contains(q, ignoreCase = true) }
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(query) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().background(c.bg).navigationBarsPadding().imePadding().testTag("characters-page")) {
        TopBar(stringResource(R.string.characters), subtitle = title, navigation = {
            IconBtn(R.drawable.ic_back, "Back", onBack)
        })
        if (characters != null && characters.index == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            return@Column
        }
        if (people.isEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f).padding(32.dp).testTag("characters-empty"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                SpriteIcon(R.drawable.ic_person, null, size = 36.dp, tint = c.accent)
                Text("No characters yet", style = MaterialTheme.typography.titleMedium, color = c.text, modifier = Modifier.padding(vertical = 12.dp))
                Text("Names appear as you read or listen. Scrolling ahead won’t add anyone.", style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
            return@Column
        }
        OutlinedTextField(
            query, { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("characters-search"),
            placeholder = { Text("Find a name or alias") },
            leadingIcon = { SpriteIcon(R.drawable.ic_search, null, tint = c.muted) },
            trailingIcon = if (query.isEmpty()) null else {{ IconBtn(R.drawable.ic_close, "Clear search", { query = "" }) }},
        )
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(if (query.isBlank()) "In order of appearance so far" else "Matching names",
                    style = ReadingType.sectionLabel, color = c.muted, modifier = Modifier.padding(20.dp, 16.dp))
            }
            if (filtered.isEmpty()) item {
                Text("No matching names", color = c.muted, modifier = Modifier.padding(horizontal = 20.dp))
            }
            items(filtered, key = { it.name }) { person ->
                CharacterRow(person) { characters?.open?.invoke(person, person.first) }
            }
        }
    }
}

@Composable
private fun CharacterRow(person: BookCharacter, onClick: () -> Unit) {
    val c = Libretto.colors
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Who is this?", onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(40.dp).background(c.accentContainer, CircleShape), contentAlignment = Alignment.Center) {
            Text(person.name.take(1), style = MaterialTheme.typography.titleMedium, color = c.onAccentContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(person.name, style = MaterialTheme.typography.titleMedium, color = c.text)
            if (person.aliases.isNotEmpty()) Text(person.aliases.joinToString(" · "), color = c.accent, style = MaterialTheme.typography.bodySmall)
            Text(person.excerpt, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(if (person.mentions == 1) "1 mention" else "${person.mentions} mentions", style = MaterialTheme.typography.labelSmall, color = c.muted)
        }
    }
    HorizontalDivider(Modifier.padding(start = 74.dp, end = 20.dp), color = c.divider)
}
