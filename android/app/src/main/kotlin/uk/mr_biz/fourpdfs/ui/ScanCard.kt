package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import uk.mr_biz.fourpdfs.R
import uk.mr_biz.fourpdfs.data.PageSize
import uk.mr_biz.fourpdfs.data.ScanEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** One scan: FAMILY-LOOK.md rule 5, each repeated entity in its own default card, padding 14 dp. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScanCard(
    entry: ScanEntry,
    busy: Boolean,
    onRename: (String, Boolean) -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDiscard: () -> Unit,
    onRemoveOriginals: () -> Unit,
    onSaveOriginals: () -> Unit,
    onPageSize: (PageSize?) -> Unit = {},
) {
    // The name being typed is the card's own until it is settled (P6b). It used to be saved
    // on every keystroke, and in a picked folder each of those saves deletes the sidecar and
    // renames a new one into its place, so typing five characters left the scan five times
    // with a moment in which it had no sidecar at all.
    var name by rememberSaveable(entry.id, entry.name) { mutableStateOf(entry.name) }
    var pageMenu by remember { mutableStateOf(false) }
    // Every way of exporting from this card settles the name first: the button, the menu entry
    // and the keyboard's Done. Tapping Export does not take focus from the name field, so
    // nothing else would save what was typed, and the export would go out under the old name.
    // The order holds because the view model runs both on its one library thread, in the
    // order they are asked for, and the rename has written the sidecar before it yields.
    val exportAsTyped = {
        onRename(name, true)
        onExport()
    }
    // Share carries the same name twice over — it is the cache copy's own file name and the
    // title on the intent — so it settles what was typed the same way Export does (P16).
    val shareAsTyped = {
        onRename(name, true)
        onShare()
    }
    val pageLabels = pageChoices()
    val menu = buildList {
        add(MenuEntry(stringResource(R.string.action_export), !busy, exportAsTyped))
        add(MenuEntry(stringResource(R.string.action_share), !busy, shareAsTyped))
        if (entry.hasOriginals) {
            add(MenuEntry(stringResource(R.string.action_save_originals), !busy, onSaveOriginals))
            add(MenuEntry(stringResource(R.string.action_remove_originals), !busy, onRemoveOriginals))
        }
        add(MenuEntry(stringResource(R.string.action_discard), !busy, onDiscard))
    }
    ContextMenuArea(entries = menu, modifier = Modifier.fillMaxWidth()) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(
                    dateFormat.format(Instant.ofEpochSecond(entry.createdSecs).atZone(ZoneId.systemDefault())),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(
                    if (entry.hasOriginals) R.string.card_details_with_originals else R.string.card_details,
                    entry.pdfPages, entry.words, entry.pdfBytes / 1024, entry.builtWith,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (entry.preview.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("${entry.preview}…", style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.card_file_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { exportAsTyped() }),
                modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) onRename(name, true) },
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = exportAsTyped, enabled = !busy) { Text(stringResource(R.string.action_export)) }
                // The card's second exit, beside the first. A TextButton, so the card keeps the
                // one emphasised button it has always had; the PMs settle styling.
                TextButton(onClick = shareAsTyped, enabled = !busy) { Text(stringResource(R.string.action_share)) }
                Box {
                    val current = entry.pageSize?.let { p -> pageLabels.first { it.first == p }.second }
                        ?: stringResource(R.string.page_follow_settings)
                    TextButton(onClick = { pageMenu = true }, enabled = !busy) {
                        Text(stringResource(R.string.card_page, current))
                    }
                    DropdownMenu(expanded = pageMenu, onDismissRequest = { pageMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.page_follow_settings)) },
                            onClick = {
                                pageMenu = false
                                onPageSize(null)
                            },
                        )
                        for ((size, label) in pageLabels) {
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                pageMenu = false
                                onPageSize(size)
                            })
                        }
                    }
                }
                TextButton(onClick = onDiscard, enabled = !busy) { Text(stringResource(R.string.action_discard)) }
                if (entry.hasOriginals) {
                    TextButton(onClick = onSaveOriginals, enabled = !busy) {
                        Text(stringResource(R.string.action_save_originals))
                    }
                    TextButton(onClick = onRemoveOriginals, enabled = !busy) {
                        Text(stringResource(R.string.action_remove_originals))
                    }
                }
            }
        }
    }
    }
}
