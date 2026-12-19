package app.orubus.exwa.ui.screens

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.*
import app.orubus.exwa.features.LocalMotion
import kotlin.math.roundToInt

// Extend only the scrolling layer. The surrounding controls keep their own hit
// targets, focus, and sharp text. Content padding leaves the end rows readable.
internal fun Modifier.behindControls(top:Dp,bottom:Dp)=layout{child,limits->
    val over=top.roundToPx()+bottom.roundToPx()
    val placeable=child.measure(limits.offset(vertical=over))
    layout(placeable.width,placeable.height-over){placeable.placeRelative(0,-top.roundToPx())}
}

@Composable
internal fun Modifier.chatFade(state:LazyListState,top:Dp,bottom:Dp):Modifier{
    if(top==0.dp && bottom==0.dp)return this
    val motion=LocalMotion.current
    val moving by animateFloatAsState(if(motion && state.isScrollInProgress)1f else 0f,
        animationSpec=tween(if(state.isScrollInProgress)110 else 210),label="Scroll softness")
    val list=rememberGraphicsLayer()
    val upper=rememberGraphicsLayer()
    val lower=rememberGraphicsLayer()
    return graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}.drawWithCache{
        val w=size.width
        val h=size.height
        val blur=if(Build.VERSION.SDK_INT>=31)BlurEffect(8.dp.toPx(),8.dp.toPx(),TileMode.Clamp) else null
        upper.renderEffect=blur
        lower.renderEffect=blur
        val paint=Paint()
        onDrawWithContent{
            if(w<1f || h<1f)return@onDrawWithContent
            val source=this
            if(blur==null)drawContent() else{
                list.record(source,layoutDirection,IntSize(w.roundToInt(),h.roundToInt())){source.drawContent()}
                drawLayer(list)
            }
            val extra=(11f+moving*7f).dp.toPx()
            val a=if(top>0.dp)minOf(top.toPx()+extra,h*.46f) else 0f
            val b=if(bottom>0.dp)minOf(bottom.toPx()+extra,h*.46f) else 0f
            fun band(start:Float,length:Float,flip:Boolean){
                if(length<1f)return
                val end=start+length
                val y0=if(flip)end else start
                val y1=if(flip)start else end
                val alpha=Brush.verticalGradient(
                    0f to Color.Transparent,.40f to Color.Black.copy(if(blur==null).025f else .07f),
                    .63f to Color.Black.copy(if(blur==null).075f else .17f),.78f to Color.Black.copy(.3f),
                    .89f to Color.Black.copy(.76f),1f to Color.Black,
                    startY=y0,endY=y1)
                clipRect(0f,start,w,end){
                    if(blur!=null){
                        val layer=if(flip)lower else upper
                        layer.record(source,layoutDirection,IntSize(w.roundToInt(),length.roundToInt().coerceAtLeast(1))){
                            translate(top=-start){drawLayer(list)}
                        }
                        drawContext.canvas.saveLayer(Rect(0f,start,w,end),paint)
                        translate(top=start){drawLayer(layer)}
                        drawRect(Brush.verticalGradient(0f to Color.Black,.68f to Color.Black,
                            1f to Color.Transparent,startY=y0,endY=y1),blendMode=BlendMode.DstIn)
                        drawContext.canvas.restore()
                    }
                    drawRect(alpha,blendMode=BlendMode.DstIn)
                }
            }
            band(0f,a,false)
            band(h-b,b,true)
        }
    }
}
