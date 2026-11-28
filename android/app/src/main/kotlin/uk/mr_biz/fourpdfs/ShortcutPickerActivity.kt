package uk.mr_biz.fourpdfs

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutManagerCompat
import uk.mr_biz.fourpdfs.ui.FourPdfsTheme
import uk.mr_biz.fourpdfs.ui.ReadingColumn

/**
 * Answers `ACTION_CREATE_SHORTCUT`: a launcher or a gesture app asks which of the app's verbs
 * to pin, and gets the chosen shortcut back. The same verbs as the dynamic shortcuts.
 */
class ShortcutPickerActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FourPdfsTheme {
                Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.shortcut_picker_title)) }) }) { padding ->
                    ReadingColumn(modifier = Modifier.padding(padding)) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                stringResource(R.string.shortcut_picker_explained),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            for (verb in AppShortcuts.verbs) {
                                VerbCard(verb) { choose(verb) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun choose(verb: AppShortcuts.Verb) {
        val result = ShortcutManagerCompat.createShortcutResultIntent(this, AppShortcuts.info(this, verb))
        setResult(Activity.RESULT_OK, result)
        finish()
    }
}

@Composable
private fun VerbCard(verb: AppShortcuts.Verb, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClick = onClick)) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(stringResource(verb.shortLabel), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(verb.longLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
