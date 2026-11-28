package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import uk.mr_biz.fourpdfs.R
import uk.mr_biz.fourpdfs.data.LicenceList

/**
 * THE OPEN-SOURCE LICENCES SCREEN, reached from Settings → About.
 *
 * MIT and Apache-2.0 both require the copyright notice and the licence text to travel with the
 * distribution, and 4PDFs shipped neither. Nothing here is written by hand: [LicenceList] reads
 * what two generators produced from the two real dependency graphs, so the page follows the build
 * instead of rotting beside it.
 *
 * 4PDFs is half Kotlin and half Rust and the two are attributed by different tools, so the page is
 * a tab row of the two — the same shape Settings uses (rule 5), for the same reason: they are
 * separate lists and reading one should not mean scrolling the other.
 *
 * Why LazyColumn where the other screens use verticalScroll: the Android tab alone is some
 * hundreds of cards holding over a megabyte of text, and composing them at once is a visible
 * stall. Only this screen needs it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicencesScreen(
    android: List<LicenceList.Entry>,
    rust: List<LicenceList.Entry>,
    rustPreamble: String,
    onBack: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(R.string.tab_licences_android, R.string.tab_licences_rust)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.action_licences)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                tabs.forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(label)) })
                }
            }
            ReadingColumn {
                val entries = if (tab == 0) android else rust
                val intro = when {
                    tab == 0 && LicenceList.isPlaceholder(android) -> stringResource(R.string.licences_debug_only)
                    tab == 0 -> stringResource(R.string.licences_android_intro, android.size)
                    else -> rustPreamble
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Text(
                            intro,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (tab != 0 || !LicenceList.isPlaceholder(android)) {
                        items(entries, key = { it.part.name + it.name + '\u0000' + it.text.length }) {
                            LicenceCard(it)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One card, in the Settings card's shape (rule 5): a titleSmall title, a bodySmall explanation
 * under it, then the control. Here the explanation is the crates a Rust licence covers or the URL
 * a POM gave in place of a text, and the control opens the text.
 */
@Composable
private fun LicenceCard(entry: LicenceList.Entry) {
    var open by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall)
            if (entry.usedBy.isNotEmpty()) {
                Text(
                    entry.usedBy.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            entry.url?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (entry.text.isNotEmpty()) {
                // Folded by default: over a megabyte of licence text unfolded is a page nobody can use.
                TextButton(onClick = { open = !open }) {
                    Text(stringResource(if (open) R.string.action_hide_licence else R.string.action_show_licence))
                }
                if (open) {
                    // A licence is prose, but it is also a legal artefact a reader may want to
                    // compare character by character: monospace and selectable, as 4Zones' log is.
                    SelectionContainer {
                        Text(
                            entry.text,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
        }
    }
}
