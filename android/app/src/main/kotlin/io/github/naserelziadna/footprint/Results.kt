package io.github.naserelziadna.footprint

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.naserelziadna.footprint.core.CheckStatus
import io.github.naserelziadna.footprint.core.NameSearch
import io.github.naserelziadna.footprint.core.Person
import io.github.naserelziadna.footprint.core.WebPage

/** A username gets its "@"; a person's name stays as it is. */
fun shownName(name: String) = if (NameSearch.isName(name)) name else "@$name"

/** A picture, with the first letter of [name] behind it until it loads or when there is none. */
@Composable
fun Avatar(picture: String?, name: String, size: Dp, shape: Shape = CircleShape) = Box(Modifier.size(size)) { Tile(picture, name, shape, size.value * 0.42f) }

@Composable
private fun Tile(picture: String?, name: String, shape: Shape, letter: Float) = Box(
    Modifier.fillMaxSize().clip(shape).background(Color.hsl(Math.floorMod(name.hashCode(), 360).toFloat(), 0.45f, 0.42f)),
    contentAlignment = Alignment.Center,
) {
    Text(name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", color = Color.White, fontSize = letter.sp, fontWeight = FontWeight.SemiBold)
    if (picture != null) AsyncImage(picture, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

/** Which sections of the results are folded away. */
class Sections(private val closed: List<String>, private val change: (List<String>) -> Unit) {
    fun isOpen(key: String) = key !in closed
    fun toggle(key: String) = change(if (key in closed) closed - key else closed + key)
}

/** A heading that folds and unfolds the [content] below it. */
fun LazyListScope.section(sections: Sections, key: String, title: String, count: Int?, note: String? = null, content: LazyListScope.() -> Unit) {
    val open = sections.isOpen(key)
    item(key = "section:$key") {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = if (open) "Collapse" else "Expand", role = Role.Button) { sections.toggle(key) }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(vertical = 10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (count != null) Text("$count", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, Modifier.rotate(if (open) 180f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open && note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open) content()
}

@Composable
fun Summary(search: SearchState, pictures: Int) {
    val found = search.rows[CheckStatus.Found].orEmpty()
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(shownName(search.username), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth()) {
                for ((count, label) in listOf(found.size to "accounts", found.count { it.knownRank != null } to "on big networks", pictures to "photos")) {
                    Column(Modifier.weight(1f)) {
                        Text("$count", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text(label, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (search.running) {
                if (search.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator({ search.checks.toFloat() / search.total }, Modifier.fillMaxWidth())
            }
            Text(search.message, style = MaterialTheme.typography.bodySmall)
            if (NameSearch.isName(search.username)) Text(
                "Usernames made from this name. An account can belong to someone else. Is it spelled differently? Type your own spelling.", style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** The profile pictures side by side: the quickest way to see whether the accounts belong together. */
@Composable
fun PictureStrip(rows: List<SiteRow>, onOpen: (SiteRow) -> Unit) = LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    items(rows, key = { it.key }) { row ->
        Column(Modifier.width(76.dp).clip(RoundedCornerShape(12.dp)).clickable { onOpen(row) }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(row.picture, row.site, 68.dp)
            Text(
                row.site, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun PhotoRow(rows: List<SiteRow>, onOpen: (SiteRow) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    rows.forEach { row ->
        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { onOpen(row) }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) { Tile(row.picture, row.site, RoundedCornerShape(16.dp), 34f) }
            Text(row.site, Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    repeat(3 - rows.size) { Spacer(Modifier.weight(1f)) }
}

@Composable
fun SiteCard(row: SiteRow, onClick: () -> Unit) = AccountCard(
    picture = row.picture, title = row.site,
    subtitle = (row.username?.let { "@$it · " } ?: "") + (row.profile.firstOrNull { it.first == "name" }?.second ?: row.url.substringAfter("://").removePrefix("www.")),
    detail = row.profile.firstOrNull { it.first == "bio" }?.second, onClick = onClick,
) {
    if (row.status == CheckStatus.Found) Confidence(row.confidence)
}

@Composable
private fun Confidence(percent: Int) = Surface(shape = CircleShape, color = statusColor(CheckStatus.Found).copy(alpha = 0.14f)) {
    Text(
        "$percent%", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = statusColor(CheckStatus.Found),
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun AccountCard(picture: String?, title: String, subtitle: String, detail: String?, onClick: () -> Unit, end: @Composable () -> Unit = {}) =
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(picture, title, 52.dp)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(
                    detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            end()
        }
    }

/** Everything known about one account. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteSheet(row: SiteRow, onSearchPicture: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Avatar(row.picture, row.site, 112.dp, RoundedCornerShape(24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.site, style = MaterialTheme.typography.headlineSmall)
                    if (row.status == CheckStatus.Found) Confidence(row.confidence)
                    else Text(row.status.label, color = statusColor(row.status), style = MaterialTheme.typography.labelLarge)
                    Text(row.category, style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            row.profile.forEach { (key, value) -> Text(value, style = if (key == "name") MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium) }
            Text(row.url, style = MaterialTheme.typography.bodySmall, color = muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.openUrl(row.url) }, Modifier.weight(1f)) { Text("Open profile") }
                FilledTonalButton(onClick = { context.copyText(row.url) }, Modifier.weight(1f)) { Text("Copy link") }
            }
            if (row.picture != null) FilledTonalButton(onClick = { onSearchPicture(row.picture) }, Modifier.fillMaxWidth()) { Text("Search this picture") }
            HorizontalDivider()
            Text("Checked by", style = MaterialTheme.typography.titleSmall)
            row.badges.forEach {
                Text(
                    "${it.engine}: ${it.status.label}" + (it.httpStatus?.let { code -> " · HTTP $code" } ?: "") +
                        if (it.detail.isEmpty()) "" else " · ${it.detail}",
                    style = MaterialTheme.typography.bodySmall, color = statusColor(it.status),
                )
            }
            if (row.protection.isNotEmpty()) Text("Protected by ${row.protection.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

/** Shown before the first search. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Welcome(state: AppState, onPick: (String) -> Unit) {
    val history by state.history.collectAsState()
    val recent = history.map { it.username }.distinct().take(8)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Where is this name in use?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "Type a username to check the big social networks first, then thousands of other sites. Type a full name, in any language, to check every usual username format of it.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (recent.isNotEmpty()) {
            Text("Recent", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { recent.forEach { SuggestionChip(onClick = { onPick(it) }, label = { Text(shownName(it)) }) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
fun LazyListScope.nameFormats(sections: Sections, usernames: List<String>, searched: Boolean, onPick: (String) -> Unit) = section(
    sections, "formats", if (usernames.isEmpty()) "No usernames for this name" else "Username formats", usernames.size.takeIf { it > 0 },
    when {
        usernames.isEmpty() -> "This name could not be written in Latin letters, which most sites need. Search looks for people with this name. Type it in Latin letters to check usernames too."
        searched -> "All checked on the big networks. Tap one to check it on every site."
        else -> "Search checks all of them on the big networks. Tap one to check only that one, on every site."
    },
) {
    if (usernames.isNotEmpty()) item(key = "format chips") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { usernames.forEach { SuggestionChip(onClick = { onPick(it) }, label = { Text(it) }) } }
    }
}

private fun noAnswer(failed: List<String>) = if (failed.isEmpty()) "" else " No answer from ${failed.joinToString(", ")}."

fun LazyListScope.peopleResults(sections: Sections, people: PeopleState) {
    if (people.running) item(key = "asking") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    else section(
        sections, "people", "People with this name", people.found.size,
        "From Bluesky, Mastodon and GitHub. Many people share a name." + noAnswer(people.failed),
    ) { items(people.found) { PersonCard(it) } }
}

fun LazyListScope.webResults(sections: Sections, web: WebState, onAsk: (AiService) -> Unit) {
    aiAnswers(sections, onAsk)
    if (web.running) {
        item(key = "web asking") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        return
    }
    val (news, pages) = web.pages.partition { page -> page.sources.all { it.endsWith("News") } }
    val note = "Pages that show this name. They can be about different people."
    section(
        sections, "pages", "Web pages", pages.size, (if (pages.isEmpty()) "No page with this name was found." else note) + noAnswer(web.failed),
    ) { items(pages) { WebCard(it) } }
    if (news.isNotEmpty()) section(sections, "news", "News", news.size) { items(news) { WebCard(it) } }
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.aiAnswers(sections: Sections, onAsk: (AiService) -> Unit) = section(
    sections, "ai", "Ask an AI", null,
    "AI answers can be wrong or mix up people with the same name, so check the sources they show.",
) {
    item(key = "ai services") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AiService.entries.forEach { SuggestionChip(onClick = { onAsk(it) }, label = { Text(it.title) }) }
        }
    }
}

@Composable
private fun WebCard(page: WebPage) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(onClick = { context.openUrl(page.url) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(listOf(page.site, page.date).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(page.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (page.summary.isNotEmpty()) Text(page.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
            Text(page.sources.joinToString(", "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun PersonCard(person: Person) {
    val context = LocalContext.current
    AccountCard(person.picture, person.name.ifEmpty { person.username }, "@${person.username}", person.source, onClick = { context.openUrl(person.url) })
}
