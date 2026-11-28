package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uk.mr_biz.fourpdfs.R
import uk.mr_biz.fourpdfs.SiteAddresses
import uk.mr_biz.fourpdfs.data.LibraryLocation
import uk.mr_biz.fourpdfs.data.PageSize
import uk.mr_biz.fourpdfs.data.Settings

/**
 * FAMILY-LOOK.md rule 5: a "← Settings" bar, a tab row of pages, each page a column of cards;
 * a card is a title (titleSmall) plus a one-line explanation (bodySmall, onSurfaceVariant)
 * and then its controls. Default filled cards, padding 14 dp, spacing 8 dp, no row icons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    libraryLabel: String,
    volumes: List<LibraryLocation.Volume>,
    busy: Boolean,
    onChange: ((Settings) -> Settings) -> Unit,
    onSelectLocation: (LibraryLocation) -> Unit,
    onPickLibraryFolder: () -> Unit,
    onPickRawFolder: () -> Unit,
    onStopRaw: () -> Unit,
    onOpenLicences: () -> Unit,
    /**
     * Open one of 4PDFs' own pages ([SiteAddresses]) in whatever the user reads the web with.
     *
     * A plain `ACTION_VIEW` and nothing more, as 4Zones' B116 settled: a tap on "User manual" has
     * no scan, no library and no document to hand over, so none of the app's other intent paths
     * apply. The caller swallows a missing browser, because a device with none cannot be helped by
     * a message and a crash from tapping a link would be the worse answer.
     */
    onOpenWebAddress: (String) -> Unit,
    versionName: String,
    versionCode: Int,
    onBack: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // The output choices live on the home screen's Scan page, beside the Scan button.
    val tabs = listOf(R.string.tab_storage, R.string.tab_look, R.string.tab_about)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.action_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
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
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tab) {
                        0 -> StoragePage(settings, libraryLabel, volumes, busy, onSelectLocation, onPickLibraryFolder, onPickRawFolder, onStopRaw)
                        1 -> LookPage(settings, onChange)
                        else -> AboutPage(versionName, versionCode, onOpenLicences, onOpenWebAddress)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsCard(title: String, explanation: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Every page preset with its label, in the order the chips show them. */
@Composable
fun pageChoices(): List<Pair<PageSize, String>> = listOf(
    PageSize.A4 to stringResource(R.string.page_a4),
    PageSize.A5 to stringResource(R.string.page_a5),
    PageSize.A3 to stringResource(R.string.page_a3),
    PageSize.Letter to stringResource(R.string.page_letter),
    PageSize.Passport to stringResource(R.string.page_passport),
    PageSize.Card to stringResource(R.string.page_card),
    PageSize.Receipt to stringResource(R.string.page_receipt),
    PageSize.Dpi300 to stringResource(R.string.page_300dpi),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoragePage(
    settings: Settings,
    libraryLabel: String,
    volumes: List<LibraryLocation.Volume>,
    busy: Boolean,
    onSelectLocation: (LibraryLocation) -> Unit,
    onPickLibraryFolder: () -> Unit,
    onPickRawFolder: () -> Unit,
    onStopRaw: () -> Unit,
) {
    SettingsCard(stringResource(R.string.card_library_location), stringResource(R.string.card_library_location_explained)) {
        val current = settings.library
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = current == LibraryLocation.Internal,
                onClick = { onSelectLocation(LibraryLocation.Internal) },
                enabled = !busy,
                label = { Text(stringResource(R.string.location_internal)) },
            )
            for (volume in volumes) {
                FilterChip(
                    selected = current == volume,
                    onClick = { onSelectLocation(volume) },
                    enabled = !busy,
                    label = { Text(volume.label) },
                )
            }
            if (current is LibraryLocation.Volume && volumes.none { it.path == current.path }) {
                FilterChip(selected = true, onClick = {}, enabled = false, label = { Text(stringResource(R.string.location_absent, current.label)) })
            }
            if (current is LibraryLocation.Picked) {
                FilterChip(selected = true, onClick = {}, label = { Text(current.label) })
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onPickLibraryFolder, enabled = !busy) { Text(stringResource(R.string.action_choose_folder)) }
        if (libraryLabel != current.label) {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.library_showing, libraryLabel), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    SettingsCard(stringResource(R.string.card_raw_captures), stringResource(R.string.card_raw_captures_explained)) {
        Text(
            settings.rawFolder?.let { stringResource(R.string.raw_copied_to, it.label) } ?: stringResource(R.string.raw_not_copied),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPickRawFolder, enabled = !busy) { Text(stringResource(R.string.action_choose_folder)) }
            if (settings.rawFolder != null) {
                TextButton(onClick = onStopRaw, enabled = !busy) { Text(stringResource(R.string.action_stop)) }
            }
        }
    }
}

@Composable
private fun LookPage(settings: Settings, onChange: ((Settings) -> Settings) -> Unit) {
    SettingsCard(stringResource(R.string.card_colours), stringResource(R.string.card_colours_explained)) {
        SwitchRow(stringResource(R.string.use_own_colours), settings.useOwnColours) { v -> onChange { it.copy(useOwnColours = v) } }
    }
}

/**
 * **WHICH BUILD THIS IS, WHAT IT IS MADE OF, AND WHERE ITS PAGES ARE.**
 *
 * About must say which build is running and link to the manual, the privacy policy and the
 * instructions for shortcut keys, as the sibling apps' About pages do (4Zones and 4Dictate carry
 * the same three rows, with the same labels). 4PDFs answers that in its own idiom —
 * [SettingsCard], its own tabs, its own Licences button — rather than by importing anything of
 * 4Zones'.
 *
 * The order is the family's: the build first, the notices under it, and the web block last. The one
 * card with no 4Zones counterpart, [R.string.card_keys], sits above that block, because 4Zones is
 * where keys live and so has no reason to explain where they went.
 *
 * The licences card keeps its place and its words. MIT and Apache-2.0 both ask for their notices to
 * travel with the distribution; the two lists behind that button are generated from the two real
 * dependency graphs, the Android one at build time and the Rust one by
 * android/scripts/generate-rust-licences.sh.
 */
@Composable
private fun AboutPage(
    versionName: String,
    versionCode: Int,
    onOpenLicences: () -> Unit,
    onOpenWebAddress: (String) -> Unit,
) {
    // The release number, which was once nowhere in the app. One line, in the family's wording,
    // so a report of a defect can name the build it happened on.
    SettingsCard(stringResource(R.string.card_build), stringResource(R.string.card_build_explained)) {
        Text(
            stringResource(R.string.build_version, versionName, versionCode),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    SettingsCard(stringResource(R.string.card_licences), stringResource(R.string.card_licences_explained)) {
        OutlinedButton(onClick = onOpenLicences) { Text(stringResource(R.string.action_licences)) }
    }
    // A sentence AND a row. The sentence because the question is asked here — a user who had
    // Ctrl+N finds nothing in the app that says where it went — and the row because the five
    // actions and how to bind them are published in the manual, which can be corrected without a
    // release. No row offers to open 4Zones: 4PDFs cannot know it is installed, and an offer that
    // dead-ends is the thing SiteAddresses' note forbids.
    SettingsCard(stringResource(R.string.card_keys), stringResource(R.string.card_keys_explained)) {
        WebRow(stringResource(R.string.action_keys_manual), SiteAddresses.MANUAL_KEYS, onOpenWebAddress)
    }
    SettingsCard(stringResource(R.string.card_web), stringResource(R.string.card_web_explained)) {
        WebRow(stringResource(R.string.web_site), SiteAddresses.SITE, onOpenWebAddress)
        WebRow(stringResource(R.string.web_manual), SiteAddresses.MANUAL, onOpenWebAddress)
        WebRow(stringResource(R.string.web_privacy), SiteAddresses.PRIVACY, onOpenWebAddress)
    }
}

/**
 * One row that leaves the app for a page of ours.
 *
 * The "\u203a" is appended here rather than written into each string, as 4Zones does it: it marks
 * "this goes somewhere else" and is not a word anyone has to approve or a translator to carry.
 */
@Composable
private fun WebRow(label: String, address: String, onOpenWebAddress: (String) -> Unit) {
    TextButton(onClick = { onOpenWebAddress(address) }) { Text("$label \u203a") }
}
