@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.orubus.exwa.glass

import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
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

// One lens per control. The icon remains sharp while the live backdrop
// is sampled beneath it. Never paint an opaque strip behind a row of lenses.
@Composable
internal fun Modifier.controlLens(
    shape:Shape=CircleShape,
    dark:Boolean=app.orubus.exwa.ui.theme.LocalPal.current.dark,
    tint:Color=Color.Transparent
):Modifier {
    if(!LocalLiquidMode.current)return this
    val edge=if(dark)Color.White else Color.Black
    return glassForeground().glassPanel(shape,dark,1.06f,8.dp,9.dp,5.dp)
        .clip(shape).background(tint)
        .background(Brush.verticalGradient(listOf(
            Color.White.copy(if(dark).12f else .18f),
            Color.White.copy(.018f),Color.Black.copy(.045f))))
        .border(.8.dp,Brush.linearGradient(listOf(Color.White.copy(.44f),
            edge.copy(.12f),edge.copy(.07f),Color.White.copy(.29f))),shape)
}

@Composable
internal fun Modifier.headerIcon():Modifier =
    if(LocalLiquidMode.current)padding(4.dp).controlLens() else this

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
    val shape = Squircle(30.dp)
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
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset.Zero,
    shape: Shape = Squircle(23.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit
) {
    val frame = shape as? Squircle ?: Squircle(23.dp)
    DropdownMenu(expanded, onDismissRequest, modifier = modifier.liquidLens(frame, containerColor),
        tonalElevation = 0.dp, shadowElevation = if(LocalLiquidMode.current) 0.dp else 5.dp,
        offset = offset, shape = frame, containerColor = liquidTint(containerColor), content = content)
}

@Composable
internal fun LiquidModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape = Squircle(32.dp),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit
) {
    val frame = shape as? Squircle ?: Squircle(32.dp)
    val glass=LocalLiquidMode.current
    // Material applies its draggable offset inside the supplied modifier.
    // Place the lens on the moving content, including handle and safe area.
    // An outer lens leaves a sheet-shaped blotch at y=0 during expansion.
    ModalBottomSheet(onDismissRequest,
        sheetState=sheetState, shape=frame, containerColor=liquidTint(containerColor),
        contentColor=contentColor, dragHandle=null,
        contentWindowInsets={WindowInsets(0,0,0,0)},
        scrimColor=if(glass)MaterialTheme.colorScheme.scrim.copy(alpha=.17f)
            else BottomSheetDefaults.ScrimColor) {
        Column(Modifier.fillMaxWidth().liquidLens(frame,containerColor).clip(frame)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            if(dragHandle!=null)Box(Modifier.align(Alignment.CenterHorizontally)){dragHandle()}
            content()
        }
    }
}

// Continuous corners flatten at the joints with the straight sides.
internal data class Squircle(val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w=size.width
        val h=size.height
        val r=minOf(w/2,h/2,with(density){radius.toPx()})
        if(r<=0f)return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f,0f,w,h))
        val a=.21f*r
        return Outline.Generic(Path().apply {
            moveTo(r,0f)
            lineTo(w-r,0f)
            cubicTo(w-a,0f,w,a,w,r)
            lineTo(w,h-r)
            cubicTo(w,h-a,w-a,h,w-r,h)
            lineTo(r,h)
            cubicTo(a,h,0f,h-a,0f,h-r)
            lineTo(0f,r)
            cubicTo(0f,a,a,0f,r,0f)
            close()
        })
    }
}

@Composable
internal fun Modifier.popupPanel(base:Color, radius:Dp=26.dp):Modifier {
    val shape=Squircle(radius)
    return liquidLens(shape,base).background(liquidTint(base),shape)
}

// Give long-press surfaces an independent window so vertical scrolling and
// entrance layers cannot be retained inside their own source image.
@Composable
internal fun GlassActions(close:()->Unit, content:@Composable ()->Unit){
    Popup(alignment=androidx.compose.ui.Alignment.TopStart, onDismissRequest=close,
        properties=PopupProperties(focusable=true,clippingEnabled=true),content=content)
}

@Composable
internal fun ExwaField(
    value:String, onValueChange:(String)->Unit, modifier:Modifier=Modifier,
    enabled:Boolean=true, readOnly:Boolean=false, singleLine:Boolean=false,
    maxLines:Int=if(singleLine)1 else Int.MAX_VALUE, minLines:Int=1, isError:Boolean=false,
    label:(@Composable ()->Unit)?=null, placeholder:(@Composable ()->Unit)?=null,
    leadingIcon:(@Composable ()->Unit)?=null, trailingIcon:(@Composable ()->Unit)?=null,
    keyboardOptions:KeyboardOptions=KeyboardOptions.Default, keyboardActions:KeyboardActions=KeyboardActions.Default,
    visualTransformation:VisualTransformation=VisualTransformation.None,
    shape:Shape=Squircle(19.dp)
){
    val glass=LocalLiquidMode.current
    val base=MaterialTheme.colorScheme.surface
    OutlinedTextField(value,onValueChange,modifier=modifier.liquidLens(shape,base),enabled=enabled,
        readOnly=readOnly,singleLine=singleLine,maxLines=maxLines,minLines=minLines,isError=isError,
        label=label,placeholder=placeholder,leadingIcon=leadingIcon,trailingIcon=trailingIcon,
        keyboardOptions=keyboardOptions,keyboardActions=keyboardActions,visualTransformation=visualTransformation,
        shape=shape,colors=if(glass)OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor=MaterialTheme.colorScheme.onSurface.copy(alpha=.19f)
        ) else OutlinedTextFieldDefaults.colors())
}

// Each full-screen dialog owns its backdrop. Nested fields and menus must
// never sample a different conversation from the obscured activity window.
@Composable
internal fun GlassWindow(content:@Composable ()->Unit){
    if(LocalLiquidMode.current) ExwaGlassRoot(Modifier.fillMaxSize()){content()}
    else content()
}
