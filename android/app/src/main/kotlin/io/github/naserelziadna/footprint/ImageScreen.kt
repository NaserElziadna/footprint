package io.github.naserelziadna.footprint

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.naserelziadna.footprint.core.ImageEngine
import io.github.naserelziadna.footprint.core.MergedMatch
import io.github.naserelziadna.footprint.core.Reports

/** Reverse image search: every chosen service is asked at once and their answers come together in one list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImageScreen(state: AppState) {
    val images = state.images
    val focus = LocalFocusManager.current
    val search by images.state.collectAsState()
    val chosen by images.services.collectAsState()
    var link by rememberSaveable { mutableStateOf("") }
    var only by rememberSaveable(search.id) { mutableStateOf<ImageEngine?>(null) }
    var copiesOnly by rememberSaveable(search.id) { mutableStateOf(false) }
    var site by rememberSaveable(search.id) { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<MergedMatch?>(null) }
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { if (it != null) images.load(it) }
    val context = LocalContext.current
    val camera = rememberLauncherForActivityResult(TakePicture()) { taken -> if (taken) images.load(context.cameraFile()) }
    fun choose() = pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))

    val picture = search.picture
    val started = search.services.isNotEmpty()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val copies = remember(search.matches) { search.matches.filter { it.exact } }
    val sites = remember(copies) { copies.groupingBy { it.best.site }.eachCount().toList().sortedByDescending { it.second } }
    val shown = remember(search.matches, only, copiesOnly, site) {
        if (copiesOnly) copies.filter { site == null || it.best.site == site } else search.matches.filter { only == null || only in it.engines }
    }

    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "input") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (picture == null) {
                    Text("Find a picture", style = MaterialTheme.typography.titleLarge)
                    Text("See which sites show a photo of yours, or where any picture comes from.", style = MaterialTheme.typography.bodyMedium, color = muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = ::choose, Modifier.weight(1f).height(48.dp), enabled = !search.loading) { Text("Choose photo") }
                        FilledTonalButton(
                            onClick = {
                                try {
                                    camera.launch(context.cameraFile())
                                } catch (_: ActivityNotFoundException) {
                                    context.toast("No camera app found.")
                                }
                            },
                            Modifier.weight(1f).height(48.dp), enabled = !search.loading,
                        ) { Text("Take photo") }
                    }
                    LinkField(link, enabled = !search.loading, onChange = { link = it }) {
                        focus.clearFocus()
                        images.searchLink(link.trim())
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            picture.preview.asImageBitmap(), contentDescription = "Chosen picture",
                            Modifier.size(if (started) 88.dp else 140.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
                        )
                        Column(Modifier.weight(1f)) {
                            if (search.running) Button(onClick = images::stop, Modifier.fillMaxWidth()) { Text("Stop") }
                            else Button(onClick = images::search, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty()) {
                                Text(if (started) "Search again" else "Search")
                            }
                            Row {
                                TextButton(onClick = ::choose) { Text("Change") }
                                TextButton(onClick = images::clear) { Text("Remove") }
                            }
                        }
                    }
                }
                if (search.loading || search.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                search.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (started) Progress(search) { images.openCheck.value = it }
            }
        }

        if (!started) item(key = "services") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Search with", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImageEngine.entries.forEach { FilterChip(it in chosen, onClick = { images.toggle(it) }, label = { Text(it.title) }) }
                }
                ImageEngine.entries.filter { it in chosen }.forEach {
                    Text("${it.title}: ${it.description}", style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Text(
                    "The picture is sent to the services selected here. Location and camera data are removed first. " +
                        "This finds copies and similar pictures. It does not recognise people.",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
        }

        if (search.matches.isNotEmpty()) item(key = "filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(only == null && !copiesOnly, onClick = { only = null; copiesOnly = false }, label = { Text("All ${search.matches.size}") })
                if (copies.isNotEmpty()) FilterChip(copiesOnly, onClick = { copiesOnly = true; only = null; site = null }, label = { Text("Copies ${copies.size}") })
                search.findings.filterValues { it.matches.isNotEmpty() }.keys.sorted().forEach { engine ->
                    FilterChip(only == engine, onClick = { only = engine; copiesOnly = false }, label = { Text("${engine.title} ${search.matches.count { engine in it.engines }}") })
                }
            }
        }
        if (copiesOnly) item(key = "sites") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                Text("This picture is on ${sites.size} ${if (sites.size == 1) "site" else "sites"}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Also counts resized, cropped and lightly edited copies. If someone uses your picture without permission, open the page and report it there.",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sites.forEach { (name, count) ->
                        FilterChip(site == name, onClick = { site = if (site == name) null else name }, label = { Text(if (count > 1) "$name $count" else name) })
                    }
                }
            }
        }
        items(shown.chunked(2)) { pair ->
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { Match(it, Modifier.weight(1f)) { opened = it } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (started && search.matches.isEmpty() && search.services.values.all { it is ServiceStatus.Done || it is ServiceStatus.Failed }) item(key = "none") {
            Text("No matches found.", Modifier.padding(16.dp), color = muted)
        }
    }
    opened?.let { MatchSheet(it) { opened = null } }
}

@Composable
private fun LinkField(link: String, enabled: Boolean, onChange: (String) -> Unit, onSearch: () -> Unit) {
    val url = link.trim()
    val valid = Reports.isWebUrl(url)
    val wrong = url.isNotEmpty() && !valid
    OutlinedTextField(
        link, onChange, Modifier.fillMaxWidth(), label = { Text("Or paste an image link") }, singleLine = true, isError = wrong, enabled = enabled,
        supportingText = if (wrong) ({ Text("Enter a full link that starts with http:// or https://") }) else null,
        trailingIcon = {
            if (link.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, contentDescription = "Clear link") }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (valid) onSearch() }),
    )
    if (valid) Button(onClick = onSearch, Modifier.fillMaxWidth(), enabled = enabled) { Text("Search this link") }
}

@Composable
private fun Progress(search: ImageSearchState, onCheck: (ImageEngine) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        if (search.labels.isNotEmpty()) Text("Looks like: ${search.labels.take(4).joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        val searching = search.services.filterValues { it == ServiceStatus.Searching }.keys
        if (searching.isNotEmpty()) Text("Asking ${searching.joinToString(", ") { it.title }}…", style = MaterialTheme.typography.bodySmall, color = muted)
        else if (search.comparing > 0) Text("Looking for exact copies…", style = MaterialTheme.typography.bodySmall, color = muted)
        val none = search.services.filterValues { it == ServiceStatus.Done(0) }.keys
        if (none.isNotEmpty()) Text("Nothing on ${none.joinToString(", ") { it.title }}", style = MaterialTheme.typography.bodySmall, color = muted)
        search.services.forEach { (engine, status) ->
            when (status) {
                is ServiceStatus.Failed -> Text("${engine.title} ${status.reason}", style = MaterialTheme.typography.bodySmall, color = muted)
                ServiceStatus.NeedsCheck -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${engine.title} wants to check that you are a person", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { onCheck(engine) }) { Text("Do it now") }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun Match(match: MergedMatch, modifier: Modifier, onClick: () -> Unit) {
    val best = match.best
    Surface(onClick, modifier, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                AsyncImage(
                    best.thumbnail, contentDescription = null,
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop,
                )
                if (match.exact || match.engines.size > 1) Surface(
                    Modifier.padding(8.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        if (match.exact) "Same picture" else "${match.engines.size} services",
                        Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            Column(Modifier.padding(10.dp)) {
                Text(
                    best.title.ifEmpty { best.site }, style = MaterialTheme.typography.titleSmall,
                    minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    best.site, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    match.engines.joinToString(", ") { it.title }, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatchSheet(match: MergedMatch, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val best = match.best
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (best.thumbnail != null) AsyncImage(
                best.thumbnail, contentDescription = null, Modifier.fillMaxWidth().heightIn(max = 320.dp), contentScale = ContentScale.Fit,
            )
            Text(best.title.ifEmpty { best.site }, style = MaterialTheme.typography.titleMedium)
            if (best.detail.isNotEmpty()) Text(best.detail, style = MaterialTheme.typography.bodyMedium)
            Text(best.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Found by ${match.engines.joinToString(", ") { it.title }}", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { context.openUrl(best.url) }) { Text("Open page") }
                TextButton(onClick = { context.copyText(best.url) }) { Text("Copy link") }
            }
        }
    }
}
