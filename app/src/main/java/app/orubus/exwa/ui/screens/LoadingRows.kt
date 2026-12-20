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

@Composable
internal fun LoadingRows(label:String,rows:Int=6) {
    val motion=rememberInfiniteTransition(label="Loading")
    val phase by motion.animateFloat(-.5f,1.5f,infiniteRepeatable(tween(1350,easing=LinearEasing)),label="Light")
    val color=MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height((rows*68).dp).semantics {contentDescription="Loading $label"}) {
        val x=phase*size.width
        val light=Brush.linearGradient(listOf(color.copy(.07f),color.copy(.16f),color.copy(.07f)),
            Offset(x-size.width*.42f,0f),Offset(x+size.width*.42f,0f))
        val unit=68.dp.toPx()
        repeat(rows){i->
            val y=i*unit
            val corner=CornerRadius(6.dp.toPx())
            if(label=="Messages"){
                val w=size.width*(if(i%3==0).55f else .72f)
                drawRoundRect(light,Offset(if(i%2==1)size.width-w else 0f,y+8.dp.toPx()),
                    Size(w,46.dp.toPx()),CornerRadius(16.dp.toPx()))
            }else{
                drawCircle(light,22.dp.toPx(),Offset(36.dp.toPx(),y+unit/2))
                val w=(size.width-92.dp.toPx()).coerceAtLeast(0f)
                drawRoundRect(light,Offset(72.dp.toPx(),y+16.dp.toPx()),Size(w*(.43f+i%3*.08f),14.dp.toPx()),corner)
                drawRoundRect(light,Offset(72.dp.toPx(),y+40.dp.toPx()),Size(w*(.92f-i%3*.12f),11.dp.toPx()),corner)
            }
        }
    }
}
