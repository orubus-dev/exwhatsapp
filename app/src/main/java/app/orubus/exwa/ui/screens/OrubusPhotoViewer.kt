package app.orubus.exwa.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

@Composable
internal fun OrubusPhotoViewer(bytes:ByteArray, close:()->Unit){
    MediaWindow(close){
        var zoom by remember(bytes){mutableFloatStateOf(1f)}
        var pan by remember(bytes){mutableStateOf(Offset.Zero)}
        var area by remember{mutableStateOf(IntSize.Zero)}
        val ratio=remember(bytes){
            val b=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,b)
            b.outWidth.coerceAtLeast(1).toFloat()/b.outHeight.coerceAtLeast(1)
        }
        val transform=rememberTransformableState{factor,delta,_->
            val prev=zoom
            zoom=(zoom*factor).coerceIn(1f,6f)
            pan=clampPhotoPan(pan*(zoom/prev)+delta,area.width.toFloat(),area.height.toFloat(),ratio,zoom)
        }
        Box(Modifier.fillMaxSize().background(Color.Black)){
            coil.compose.AsyncImage(bytes,"Photo",Modifier.fillMaxSize().onSizeChanged{area=it;pan=Offset.Zero}
                .transformable(transform).pointerInput(bytes){
                    detectTapGestures(onDoubleTap={zoom=if(zoom>1f)1f else 2.5f;pan=Offset.Zero})
                }.graphicsLayer {scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y})
            IconButton(close,Modifier.statusBarsPadding().align(Alignment.TopStart)){
                Icon(Icons.Filled.Close,"Close photo",tint=Color.White)
            }
        }
    }
}
