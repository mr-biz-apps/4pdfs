package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * FAMILY-LOOK.md rule 8: on a wide screen a single column stops at a reading cap and is
 * centred; below the cap nothing changes. Written once, around the screen host.
 */
val ReadingCap = 720.dp

@Composable
fun ReadingColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = ReadingCap)) { content() }
    }
}
