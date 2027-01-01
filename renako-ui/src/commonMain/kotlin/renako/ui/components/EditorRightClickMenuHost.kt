package renako.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiItem
import kotlin.math.roundToInt

/**
 * Clean desktop/editor right-click menu host backed by [MochiDropdown].
 *
 * Unlike `MochiContextMenu` (which is an iOS-style press-and-hold card preview that adds a
 * press-scale bounce animation to every left-click), this host ONLY reacts to secondary
 * right-clicks (`isSecondaryPressed`) and NEVER intercepts or animates normal left-click / touch
 * editing inside Folio, Canvas, or Grid!
 */
@Composable
fun EditorRightClickMenuHost(
    items: List<MochiItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var anchorOffset by remember { mutableStateOf(IntOffset.Zero) }
    val immutableItems = remember(items) { items.toImmutableList() }

    Box(
        modifier = modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        val pos = event.changes.firstOrNull()?.position
                        if (pos != null) {
                            anchorOffset = IntOffset(pos.x.roundToInt(), pos.y.roundToInt())
                            expanded = true
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
        },
    ) {
        content()

        // Invisible 1dp anchor positioned at the exact mouse right-click point
        Box(
            modifier = Modifier
                .offset { anchorOffset }
                .size(1.dp)
                .alpha(0f),
        ) {
            MochiDropdown(
                expanded = expanded,
                onExpandedChange = { expanded = it },
                items = immutableItems,
                onItemClick = { idx ->
                    expanded = false
                    onItemClick(idx)
                },
            ) {
                Box(Modifier.size(1.dp))
            }
        }
    }
}
