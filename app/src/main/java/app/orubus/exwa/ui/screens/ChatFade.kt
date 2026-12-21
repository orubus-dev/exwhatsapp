package app.orubus.exwa.ui.screens

import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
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

// Fade the region behind the controls first. A fixed fraction of the viewport
// can end halfway through the title when the keyboard opens in landscape.
internal fun controlBand(height:Float,reach:Float,opposite:Float,extra:Float):Float{
    if(reach<=0f)return 0f
    val room=(height-reach-opposite).coerceAtLeast(0f)
    return minOf(height,reach+minOf(extra,room*.16f))
}

@Composable
internal fun Modifier.chatFade(state:LazyListState,top:Dp,bottom:Dp, flatBackground:Color?=null,behindBars:Boolean=false):Modifier{
    if(top==0.dp && bottom==0.dp)return this
    // A fitted conversation already has padding for both controls, so
    // nothing travels behind them. Keep the wallpaper gradients, but avoid
    // allocating a full offscreen mask until the timeline can actually move.
    if(behindBars){
        val scrollable by remember(state){derivedStateOf{
            state.canScrollBackward || state.canScrollForward || state.isScrollInProgress
        }}
        if(!scrollable)return this
    }
    val motion=LocalMotion.current
    val moving by animateFloatAsState(if(motion && state.isScrollInProgress)1f else 0f,
        animationSpec=tween(if(state.isScrollInProgress)110 else 210),label="Scroll softness")
    // On Android 8–11 a flat inbox can be faded with two short gradients.
    // This avoids compositing a full-screen texture on every scroll frame.
    // Photos, patterned wallpapers and real blur still use the layered mask.
    if (Build.VERSION.SDK_INT < 31 && flatBackground != null && flatBackground.alpha == 1f) {
        return drawWithCache {
            val h = size.height
            val extra = (11f+moving*7f).dp.toPx()
            val upper = if(top>0.dp) minOf(top.toPx()+extra,h*.46f) else 0f
            val lower = if(bottom>0.dp) minOf(bottom.toPx()+extra,h*.46f) else 0f
            val head = if (upper>=1f) fadeBrush(0f,upper,false,flatBackground) else null
            val foot = if (lower>=1f) fadeBrush(h,h-lower,false,flatBackground) else null
            onDrawWithContent {
                drawContent()
                if(head!=null) clipRect(0f,0f,size.width,upper) { drawRect(head) }
                if(foot!=null) clipRect(0f,h-lower,size.width,h) { drawRect(foot) }
            }
        }
    }
    val list=rememberGraphicsLayer()
    val upper=rememberGraphicsLayer()
    val lower=rememberGraphicsLayer()
    return graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}.drawWithCache{
        val w=size.width
        val h=size.height
        val radius=if(behindBars)2.4.dp.toPx() else 8.dp.toPx()
        val blur=if(Build.VERSION.SDK_INT>=31)BlurEffect(radius,radius,TileMode.Clamp) else null
        upper.renderEffect=blur
        lower.renderEffect=blur
        val paint=Paint().apply { if(behindBars) blendMode=BlendMode.Plus }
        onDrawWithContent{
            if(w<1f || h<1f)return@onDrawWithContent
            val source=this
            if(blur==null)drawContent() else{
                // Record drawContent on the list canvas before sampling the two bands.
                list.record(size=IntSize(w.roundToInt(),h.roundToInt())){source.drawContent()}
                drawLayer(list)
            }
            val extra=if(behindBars)10.dp.toPx() else (11f+moving*7f).dp.toPx()
            val head=top.toPx()
            val foot=bottom.toPx()
            val a=if(behindBars)controlBand(h,head,foot,extra) else if(head>0f)minOf(head+extra,h*.46f) else 0f
            val b=if(behindBars)controlBand(h,foot,head,2.dp.toPx()) else if(foot>0f)minOf(foot+extra,h*.46f) else 0f
            fun band(start:Float,length:Float,flip:Boolean){
                if(length<1f)return
                val end=start+length
                val y0=if(flip)end else start
                val y1=if(flip)start else end
                val boundary=((if(flip)foot else head)/length).coerceIn(.01f,.999f)
                val alpha=if(behindBars)controlBrush(y0,y1,boundary,blur!=null)
                    else fadeBrush(y0,y1,blur!=null,null)
                clipRect(0f,start,w,end){
                    if(blur!=null){
                        val layer=if(flip)lower else upper
                        layer.record(source,layoutDirection,IntSize(w.roundToInt(),length.roundToInt().coerceAtLeast(1))){
                            translate(top=-start){drawLayer(list)}
                        }
                        // Crossfade complementary masks in the isolated timeline.
                        // Overlay alone leaves sharp glyphs beneath the softened copy.
                        val softness=if(behindBars) Brush.verticalGradient(
                            0f to Color.Black,boundary*.60f to Color.Black,
                            boundary*.82f to Color.Black.copy(.72f),
                            boundary to Color.Black.copy(if(flip).14f else .28f),1f to Color.Transparent,
                            startY=y0,endY=y1)
                        else Brush.verticalGradient(0f to Color.Black,.68f to Color.Black,
                            1f to Color.Transparent,startY=y0,endY=y1)
                        if(behindBars)drawRect(softness,blendMode=BlendMode.DstOut)
                        drawContext.canvas.saveLayer(Rect(0f,start,w,end),paint)
                        translate(top=start){drawLayer(layer)}
                        drawRect(softness,blendMode=BlendMode.DstIn)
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

// For an opaque background, covering content with (1 - opacity) gives the
// same result as masking it with opacity and compositing it over that surface.
internal fun fadeColor(opacity:Float, surface:Color?):Color =
    surface?.copy(alpha=1f-opacity) ?: Color.Black.copy(alpha=opacity)

// Keep the darker part of the mask under the subtitle and composer.
// Real blur can retain more color than the fallback on older Android.
private fun controlBrush(from:Float,to:Float,boundary:Float,blur:Boolean) =
    Brush.verticalGradient(
        0f to Color.Transparent,
        boundary*.58f to fadeColor(if(blur).28f else .012f,null),
        boundary*.87f to fadeColor(if(blur).58f else .035f,null),
        boundary to fadeColor(if(blur).88f else .19f,null),
        boundary+(1f-boundary)*.55f to fadeColor(.92f,null),
        1f to Color.Black,
        startY=from,endY=to)

private fun fadeBrush(from:Float,to:Float,blur:Boolean,surface:Color?) =
    Brush.verticalGradient(
        0f to fadeColor(0f,surface),
        .40f to fadeColor(if(blur).07f else .025f,surface),
        .63f to fadeColor(if(blur).17f else .075f,surface),
        .78f to fadeColor(.30f,surface),
        .89f to fadeColor(.76f,surface),
        1f to fadeColor(1f,surface),
        startY=from,endY=to)
