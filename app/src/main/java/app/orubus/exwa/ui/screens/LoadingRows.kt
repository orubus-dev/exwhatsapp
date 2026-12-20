package app.orubus.exwa.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

// Match the silhouette of each destination. The phase is read at draw time,
// so the lists do not recompose or run network work for each shimmer frame.
@Composable
internal fun LoadingRows(label:String,rows:Int=7) {
    val moving=app.orubus.exwa.features.LocalMotion.current
    val phase=if(moving)rememberInfiniteTransition(label="Loading").animateFloat(
        -.48f,1.48f,infiniteRepeatable(tween(1220,easing=LinearEasing)),label="Highlight") else null
    val color=MaterialTheme.colorScheme.onSurface
    val stories=label=="Status"
    val groups=label=="Groups"
    val lines=rows.coerceIn(1,16)
    val ios=LocalIos.current
    val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f,2f)-1f
    val tileWidth=100f+28f*scale
    val tileHeight=(if(ios)182f else 160f)+40f*scale
    val rowDp=when(label){"Groups"->80;"Contacts","Recipients","Settings"->60;else->72}
    val rtl=androidx.compose.ui.platform.LocalLayoutDirection.current==LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height((if(stories)tileHeight else lines*rowDp.toFloat()).dp)
        .clipToBounds().then(if(rtl)Modifier.graphicsLayer(scaleX=-1f) else Modifier)
        .semantics {contentDescription="Loading $label";progressBarRangeInfo=ProgressBarRangeInfo.Indeterminate}) {
        if(size.width<=1f || size.height<=1f)return@Canvas
        val x=(phase?.value?:.35f)*size.width
        val light=Brush.linearGradient(listOf(color.copy(.08f),color.copy(.21f),color.copy(.08f)),
            Offset(x-size.width*.36f,0f),Offset(x+size.width*.36f,0f))
        val d=density
        fun bar(left:Float,y:Float,width:Float,height:Float,r:Float=6f){
            if(width>0)drawRoundRect(light,Offset(left*d,y*d),Size(width*d,height*d),CornerRadius(r*d))
        }
        val w=size.width/d
        if(stories){
            repeat((w/(tileWidth+8f)).toInt()+1){i->
                val left=16f+i*(tileWidth+8f)
                val own=ios && i==0
                val x0=left+(if(own)tileWidth/2 else if(ios)25f else 29f)
                val cy=if(own)49f else if(ios)31f else 28f
                drawRoundRect(color.copy(.055f),Offset(left*d,0f),Size(tileWidth*d,tileHeight*d),
                    CornerRadius((if(ios)13f else 17f)*d))
                drawCircle(light,(if(ios)23f else 20f)*d,Offset(x0*d,cy*d))
                if(i==0)drawCircle(light,9*d,Offset((x0+16f)*d,(cy+16f)*d))
                bar(left+10f,tileHeight-23f,tileWidth-20f,11f)
            }
        }else repeat(lines){i->
            val y=(rowDp*i).toFloat()
            val right=w-14
            when(label){
                "Messages"->{
                    val width=w*when(i%4){0->.54f;1->.67f;2->.39f;else->.72f}
                    bar(if(i%3==1)right-width else 12f,y+6,width,if(i%3==1)56f else 40f,18f)
                }
                else->{
                    val cy=y+rowDp/2f
                    if(groups)bar(16f,cy-24,48f,48f,15f)
                    else drawCircle(light,if(rowDp<70)20*d else 24*d,Offset(38*d,cy*d))
                    val space=(w-144).coerceAtLeast(0f)
                    bar(78f,cy-17,space*(.52f+i%3*.13f),13f)
                    bar(78f,cy+6,space*(.98f-i%3*.16f),10f)
                    if(label=="Calls")drawCircle(light,10*d,Offset((right-14)*d,cy*d))
                    if(label=="Chats"){
                        bar(right-38,cy-17,38f,9f)
                        if(i%3==1)drawCircle(light,9*d,Offset((right-9)*d,(cy+11)*d))
                    }
                }
            }
        }
    }
}
