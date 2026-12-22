package io.github.naserelziadna.footprint

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Raise this when the text changes in a way that people have to agree to again. */
const val TERMS_VERSION = 2

private val terms = listOf(
    "Use Footprint for" to
        "Finding your own accounts, finding copies of your own pictures, and research that you have permission or a legal right to do.",
    "Do not use it to" to
        "Stalk, harass, threaten, blackmail or impersonate anyone, find or follow a person who does not want contact, get into accounts, " +
        "or break the law or the rules of the sites it checks.",
    "Results can be wrong" to
        "An account with a matching name can belong to someone else. Never treat a result as proof of who somebody is. " +
        "The app comes without any warranty.",
    "Your responsibility" to
        "You use Footprint at your own risk. You alone are responsible for what you search and what you do with the results.",
)

private val privacy = listOf(
    "Respect other people's privacy" to
        "Do not collect, publish or share private information about someone without their permission.",
    "What leaves your phone" to
        "Usernames and names go to the sites and services being searched. Pictures go to the image services you select, " +
        "after location and camera data are removed. Those sites see your internet address and follow their own privacy policies.",
    "What stays on your phone" to
        "History, settings and the log. Footprint has no account, ads or tracking, and its makers receive nothing unless you share it. " +
        "You can delete saved searches in History and clear the log in Settings.",
)

/** Shown before anything else until the person agrees. */
@Composable
fun TermsScreen(onAgree: () -> Unit, onDecline: () -> Unit) = Surface(Modifier.fillMaxSize()) {
    var lawful by rememberSaveable { mutableStateOf(false) }
    var read by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("Before you start", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            TermsText()
            Spacer(Modifier.height(12.dp))
        }
        Confirm("I will not use Footprint to harm anyone or for anything illegal.", lawful) { lawful = it }
        Confirm("I accept the terms and privacy notice, and I am responsible for how I use the app.", read) { read = it }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onDecline, Modifier.height(48.dp)) { Text("Close app") }
            Button(onClick = onAgree, Modifier.weight(1f).height(48.dp), enabled = lawful && read) { Text("Agree and continue") }
        }
    }
}

@Composable
private fun Confirm(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Checkbox(checked, onCheckedChange = null)
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun TermsText() = Column {
    Surface(
        Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Do not use this app to harm anyone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "Illegal use, stalking, harassment and blackmail are forbidden. You are responsible for everything you do with it.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    listOf("Terms of use" to terms, "Privacy" to privacy).forEach { (title, parts) ->
        Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
        parts.forEach { (heading, text) ->
            Text(heading, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The same text again, for the settings. */
@Composable
fun TermsDialog(onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    text = { Column(Modifier.verticalScroll(rememberScrollState())) { TermsText() } },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
)
