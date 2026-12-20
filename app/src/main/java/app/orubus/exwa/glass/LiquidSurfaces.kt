@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.orubus.exwa.glass

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

// Put the lens under the Material surface so only the backdrop is filtered.
// Preserve Material focus handling, dismiss gestures, semantics and insets.
@Composable
internal fun Modifier.liquidLens(shape: Shape, base: Color): Modifier =
    if (LocalLiquidMode.current) glassPanel(shape, dark = base.luminance() < .45f,
        intensity = 1.12f, blur = 7.dp, edgeWidth = 15.dp, distort = 10.dp)
    else this

@Composable
internal fun liquidTint(base: Color): Color =
    if (LocalLiquidMode.current) Color.Transparent else base

// Reserve the dock in scrollable content, so the last item can scroll clear
// without masking the live backdrop with an empty strip below the list.
@Composable
internal fun liquidDockInset() = if (LocalLiquidMode.current) 88.dp else 0.dp

@Composable
internal fun LiquidAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor
) {
    val shape = AlertDialogDefaults.shape
    AlertDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton,
        modifier = Modifier.liquidLens(shape, containerColor), shape = shape,
        dismissButton = dismissButton, icon = icon, title = title, text = text,
        containerColor = liquidTint(containerColor), titleContentColor = titleContentColor,
        textContentColor = textContentColor)
}

@Composable
internal fun LiquidDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    offset: DpOffset = DpOffset.Zero,
    modifier: Modifier = Modifier,
    shape: Shape = if (LocalLiquidMode.current) RoundedCornerShape(20.dp) else MenuDefaults.shape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(expanded, onDismissRequest, modifier = modifier.liquidLens(shape, containerColor),
        offset = offset, shape = shape, containerColor = liquidTint(containerColor), content = content)
}

@Composable
internal fun LiquidModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(onDismissRequest, modifier = Modifier.liquidLens(shape, containerColor),
        sheetState = sheetState, shape = shape, containerColor = liquidTint(containerColor),
        contentColor = contentColor, dragHandle = dragHandle, content = content,
        scrimColor = if (LocalLiquidMode.current) MaterialTheme.colorScheme.scrim.copy(alpha = .22f)
                     else BottomSheetDefaults.ScrimColor)
}
