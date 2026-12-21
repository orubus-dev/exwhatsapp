package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.HistoryReader

/** Explicit user choice only. Never match people by similar profile names.
 * The display choice does not change the remote address used for sending. */
@Composable
internal fun ContactPicker(onCancel: () -> Unit, onPick: (HistoryReader.Contact) -> Unit) {
    val ctx = LocalContext.current
    var contacts by remember { mutableStateOf<List<HistoryReader.Contact>?>(null) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<HistoryReader.Contact?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(ctx) {
        try { contacts = HistoryReader(ctx).contacts() }
        catch (_: android.database.sqlite.SQLiteException) { failed = true }
    }
    val results = remember(query, contacts) {
        val digits = query.filter(Char::isDigit)
        contacts.orEmpty().filter { it.name.contains(query.trim(), true) ||
            (digits.isNotBlank() && it.number.contains(digits)) }
    }
    val match = selected
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (match == null) "Imported contacts" else "Confirm contact") },
        text = {
            Column {
                if (match != null) {
                    Text(match.name, style = MaterialTheme.typography.titleMedium)
                    Text(HistoryReader.formatted(match.number))
                    Spacer(Modifier.height(12.dp))
                    Text("This changes the label on this device only. Messages still go to the original chat.")
                } else {
                    OutlinedTextField(query, { query = it }, label = { Text("Search name or number") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    when {
                        failed -> Text("Couldn’t open the contact list.")
                        contacts == null -> LoadingRows("Contacts",3)
                        results.isEmpty() -> Text("No matching contacts")
                        else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(results, key = { it.jid }) { person ->
                                Column(Modifier.fillMaxWidth().clickable { selected = person }.padding(vertical = 10.dp)) {
                                    Text(person.name, style = MaterialTheme.typography.titleMedium)
                                    Text(HistoryReader.formatted(person.number), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { if (match != null) TextButton(onClick = { onPick(match) }) { Text("Confirm match") } },
        dismissButton = { TextButton(onClick = { if (match != null) selected = null else onCancel() }) { Text("Back") } }
    )
}
