package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uk.mr_biz.fourpdfs.HomePage
import uk.mr_biz.fourpdfs.R
import uk.mr_biz.fourpdfs.data.ImageMode
import uk.mr_biz.fourpdfs.data.OriginalsPolicy
import uk.mr_biz.fourpdfs.data.PageSize
import uk.mr_biz.fourpdfs.data.Resolution
import uk.mr_biz.fourpdfs.data.ScanEntry
import uk.mr_biz.fourpdfs.data.Settings

/**
 * Rule 4: app name top left, the gear top right. Below the bar a tab row of two pages, the
 * way Settings reaches its pages (rule 5): Scan, the output choices with the Scan button
 * (the app opens here), and Library, the scans. Rule 8: the reading cap is written once,
 * around the page host.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    page: HomePage,
    onPage: (HomePage) -> Unit,
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    entries: List<ScanEntry>,
    status: String,
    busy: Boolean,
    onScan: () -> Unit,
    onSettings: () -> Unit,
    onRename: (String, String, Boolean) -> Unit,
    onExport: (String) -> Unit,
    onShare: (String) -> Unit,
    onDiscard: (String) -> Unit,
    onRemoveOriginals: (String) -> Unit,
    onSaveOriginals: (String) -> Unit,
    onPageSize: (String, PageSize?) -> Unit = { _, _ -> },
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge) },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.action_settings))
                    }
                },
            )
        },
    ) { padding ->
        val background = listOf(
            MenuEntry(stringResource(R.string.action_scan), !busy, onScan),
            MenuEntry(stringResource(R.string.action_settings), true, onSettings),
        )
        ContextMenuArea(entries = background, modifier = Modifier.padding(padding).fillMaxSize(), longPress = false) {
            Column(modifier = Modifier.fillMaxSize()) {
                // The pages are named as the launcher shortcuts already name them.
                val tabs = listOf(HomePage.Scan to R.string.shortcut_scan, HomePage.Library to R.string.shortcut_library)
                TabRow(selectedTabIndex = page.ordinal) {
                    for ((value, label) in tabs) {
                        Tab(selected = page == value, onClick = { onPage(value) }, text = { Text(stringResource(label)) })
                    }
                }
                ReadingColumn(modifier = Modifier.weight(1f)) {
                    when (page) {
                        HomePage.Scan -> ScanPage(settings, onChange, status, busy, onScan)
                        HomePage.Library -> LibraryPage(
                            entries, status, busy, onRename, onExport, onShare, onDiscard, onRemoveOriginals,
                            onSaveOriginals, onPageSize,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The Scan button and status line pinned at the top, then every output choice as
 * Settings › Output had them: the cards scroll beneath, the button stays in reach.
 */
@Composable
private fun ScanPage(
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    status: String,
    busy: Boolean,
    onScan: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Scan sits at the top, above the cards (a deliberate choice), and stays put
        // while the cards scroll beneath it.
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
            Button(onClick = onScan, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_scan))
            }
            Spacer(Modifier.height(8.dp))
            Text(status, style = MaterialTheme.typography.bodyMedium)
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutputCards(settings, onChange)
        }
    }
}

/** The scan cards, exactly as the single home page had them. */
@Composable
private fun LibraryPage(
    entries: List<ScanEntry>,
    status: String,
    busy: Boolean,
    onRename: (String, String, Boolean) -> Unit,
    onExport: (String) -> Unit,
    onShare: (String) -> Unit,
    onDiscard: (String) -> Unit,
    onRemoveOriginals: (String) -> Unit,
    onSaveOriginals: (String) -> Unit,
    onPageSize: (String, PageSize?) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item {
            Text(status, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            if (entries.isEmpty()) {
                Text(
                    stringResource(R.string.empty_library),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(entries, key = { it.id }) { entry ->
            ScanCard(
                entry = entry,
                busy = busy,
                onRename = { name, settle -> onRename(entry.id, name, settle) },
                onExport = { onExport(entry.id) },
                onShare = { onShare(entry.id) },
                onDiscard = { onDiscard(entry.id) },
                onRemoveOriginals = { onRemoveOriginals(entry.id) },
                onSaveOriginals = { onSaveOriginals(entry.id) },
                onPageSize = { size -> onPageSize(entry.id, size) },
            )
            Spacer(Modifier.height(8.dp).fillMaxWidth())
        }
    }
}

@Composable
private fun OutputCards(settings: Settings, onChange: ((Settings) -> Settings) -> Unit) {
    SettingsCard(stringResource(R.string.card_page_size), stringResource(R.string.card_page_size_explained)) {
        Choices(pageChoices(), settings.pageSize) { v -> onChange { it.copy(pageSize = v) } }
        Spacer(Modifier.height(8.dp))
        SwitchRow(stringResource(R.string.place_on_a4), settings.placeOnA4) { v -> onChange { it.copy(placeOnA4 = v) } }
        Text(stringResource(R.string.place_on_a4_explained), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        SwitchRow(stringResource(R.string.split_spreads), settings.splitSpreads) { v -> onChange { it.copy(splitSpreads = v) } }
        Text(stringResource(R.string.split_spreads_explained), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsCard(stringResource(R.string.card_image), stringResource(R.string.card_image_explained)) {
        Choices(
            listOf(
                ImageMode.Gray to stringResource(R.string.image_greyscale),
                ImageMode.BlackWhite to stringResource(R.string.image_black_white),
                ImageMode.Color to stringResource(R.string.image_colour),
            ),
            settings.imageMode,
        ) { v -> onChange { it.copy(imageMode = v) } }
        if (settings.imageMode != ImageMode.BlackWhite) {
            Spacer(Modifier.height(8.dp))
            // The drag is the UI's own until the finger lifts (P4 part 1). This used to save on
            // every tick: one drag across the range was dozens of writes of settings.json, and
            // a settings file left malformed loses the user's library location without a word.
            // The label follows the finger, so the slider feels no different.
            var dragging by remember { mutableStateOf<Float?>(null) }
            val shown = dragging?.toInt()?.coerceIn(20, 95) ?: settings.jpegQuality
            Text(stringResource(R.string.jpeg_quality, shown), style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = dragging ?: settings.jpegQuality.toFloat(),
                onValueChange = { v -> dragging = v },
                onValueChangeFinished = {
                    val chosen = dragging?.toInt()?.coerceIn(20, 95)
                    dragging = null
                    if (chosen != null) onChange { it.copy(jpegQuality = chosen) }
                },
                valueRange = 20f..95f,
            )
        }
    }
    SettingsCard(stringResource(R.string.card_resolution), stringResource(R.string.card_resolution_explained)) {
        Choices(
            listOf(
                Resolution.Original to stringResource(R.string.resolution_original),
                Resolution.Dpi300 to stringResource(R.string.resolution_dpi, 300),
                Resolution.Dpi200 to stringResource(R.string.resolution_dpi, 200),
                Resolution.Dpi150 to stringResource(R.string.resolution_dpi, 150),
                Resolution.Dpi100 to stringResource(R.string.resolution_dpi, 100),
                Resolution.Dpi75 to stringResource(R.string.resolution_dpi, 75),
            ),
            settings.resolution,
        ) { v -> onChange { it.copy(resolution = v) } }
    }
    SettingsCard(stringResource(R.string.card_originals), stringResource(R.string.card_originals_explained)) {
        Choices(
            listOf(
                OriginalsPolicy.Never to stringResource(R.string.originals_never),
                OriginalsPolicy.UntilExport to stringResource(R.string.originals_until_export),
                OriginalsPolicy.Always to stringResource(R.string.originals_keep),
            ),
            settings.originals,
        ) { v -> onChange { it.copy(originals = v) } }
    }
    // A label with no explanation line, deliberately.
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            SwitchRow(stringResource(R.string.ocr_document), settings.ocr) { v -> onChange { it.copy(ocr = v) } }
        }
    }
}
