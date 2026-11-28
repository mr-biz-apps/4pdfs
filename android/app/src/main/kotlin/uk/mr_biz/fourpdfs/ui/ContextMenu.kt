package uk.mr_biz.fourpdfs.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset

/** One entry of a context menu; `enabled` false shows it greyed. */
class MenuEntry(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * A right-click (mouse secondary button) or long-press (touch) context menu, as a DeX desktop
 * expects. The menu opens at the pointer. Wrap the content that should answer to it; primary
 * clicks pass through untouched.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContextMenuArea(
    entries: List<MenuEntry>,
    modifier: Modifier = Modifier,
    longPress: Boolean = true,
    content: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var at by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            at = event.changes.first().position
                            open = true
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .then(
                if (longPress) {
                    Modifier.combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = {},
                        onLongClick = { open = true },
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        content()
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            offset = with(density) { DpOffset(at.x.toDp(), at.y.toDp()) },
        ) {
            for (entry in entries) {
                DropdownMenuItem(
                    text = { Text(entry.label) },
                    enabled = entry.enabled,
                    onClick = {
                        open = false
                        entry.onClick()
                    },
                )
            }
        }
    }
}
