package app.orubus.exwa.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    val rowDp=if(stories)104 else if(groups)80 else if(label=="Contacts")60 else 72
    Canvas(Modifier.fillMaxWidth().height((if(stories)rowDp else lines*rowDp).dp)
        .semantics {contentDescription="Loading $label"}) {
        val x=(phase?.value?:.35f)*size.width
        val light=Brush.linearGradient(listOf(color.copy(.08f),color.copy(.21f),color.copy(.08f)),
            Offset(x-size.width*.36f,0f),Offset(x+size.width*.36f,0f))
        val d=density
        fun bar(left:Float,y:Float,width:Float,height:Float,r:Float=6f){
            if(width>0)drawRoundRect(light,Offset(left*d,y*d),Size(width*d,height*d),CornerRadius(r*d))
        }
        val w=size.width/d
        if(stories){
            repeat((w/78).toInt()+1){i->
                val left=12f+i*78f
                drawCircle(light,29*d,Offset((left+29)*d,37*d))
                bar(left+1,77f,56f,10f)
            }
        }else repeat(lines){i->
            val y=(rowDp*i).toFloat()
            val right=w-14
            when(label){
                "Messages"->{
                    val width=w*listOf(.54f,.67f,.39f,.72f)[i%4]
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
