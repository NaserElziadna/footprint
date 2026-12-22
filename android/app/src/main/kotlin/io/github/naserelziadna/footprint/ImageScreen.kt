package io.github.naserelziadna.footprint

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.naserelziadna.footprint.core.ImageEngine
import io.github.naserelziadna.footprint.core.Reports

/** Reverse image search: pick a photo or paste a link, then choose where to look for it. */
@Composable
fun ImageScreen(state: AppState) {
    val context = LocalContext.current
    val image by state.image.collectAsState()
    var link by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? -> if (uri != null) state.loadImage(uri) }
    val url = link.trim()
    val picture = image.picture
    val validLink = url.isNotEmpty() && Reports.isWebUrl(url)

    fun search(engine: ImageEngine) {
        state.imageQuery = if (picture != null) ImageQuery.Photo(engine, picture.jpeg) else ImageQuery.Link(engine, url)
        context.startActivity(Intent(context, ImageResultActivity::class.java))
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (picture != null) Image(
            picture.preview.asImageBitmap(), contentDescription = "Chosen photo",
            Modifier.fillMaxWidth().heightIn(max = 280.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                enabled = !image.loading,
            ) { Text(if (picture == null) "Choose photo" else "Choose another") }
            if (picture != null) TextButton(onClick = state::clearImage) { Text("Remove") }
        }
        if (image.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        image.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (picture == null) OutlinedTextField(
            link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Or paste an image link") }, singleLine = true,
            isError = url.isNotEmpty() && !validLink,
            supportingText = if (url.isNotEmpty() && !validLink) ({ Text("Enter a full link that starts with http:// or https://") }) else null,
            trailingIcon = {
                if (link.isNotEmpty()) IconButton(onClick = { link = "" }) { Icon(Icons.Default.Clear, contentDescription = "Clear link") }
            },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        )

        Text("Search with", style = MaterialTheme.typography.titleMedium)
        val ready = !image.loading && (picture != null || validLink)
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Column {
            ImageEngine.entries.forEach { engine ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = ready) { search(engine) }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(engine.title, style = MaterialTheme.typography.titleMedium, color = if (ready) MaterialTheme.colorScheme.primary else muted)
                        Text(engine.description, style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                    if (ready) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
                HorizontalDivider()
            }
        }
        Text(
            "The picture is sent only to the site you tap. Location and camera data are removed from photos first. " +
                "A similar picture does not prove who someone is.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
    }
}
