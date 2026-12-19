package app.orubus.exwa.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
internal fun LineSymbol(name:String,color:Color,description:String?=null,solid:Boolean=false,modifier:Modifier=Modifier.size(24.dp)){
    Canvas(modifier.semantics{if(description!=null)contentDescription=description}){
        val px=size.minDimension/24f
        scale(px,px,Offset.Zero){
            val pen=Stroke(if(solid)2.1f else 1.65f,cap=StrokeCap.Round,join=StrokeJoin.Round)
            val paint=if(solid)Fill else pen
            fun line(a:Float,b:Float,c:Float,d:Float)=drawLine(color,Offset(a,b),Offset(c,d),pen.width,StrokeCap.Round)
            when(name){
                "Chats" -> {
                    val front=Path().apply{
                        moveTo(5f,15.5f);cubicTo(-1f,11f,1.8f,3f,10f,3f)
                        cubicTo(20.4f,3f,21.3f,17f,10f,17f)
                        lineTo(8.5f,16.8f);lineTo(3.7f,18.1f);close()
                    }
                    drawPath(front,color,style=paint)
                    drawPath(Path().apply{
                        moveTo(20f,10f);quadraticBezierTo(24f,14f,20f,18f)
                        lineTo(21f,21f);lineTo(17f,20f);quadraticBezierTo(14f,21f,11f,19.5f)
                    },color,style=pen)
                }
                "Updates" -> {
                    for(i in 0..2)drawArc(color,i*120f+8f,102f,false,Offset(2f,2f),Size(20f,20f),style=pen)
                    drawCircle(color,6.35f,Offset(12f,12f),style=paint)
                }
                "Groups" -> {
                    drawCircle(color,3.1f,Offset(12f,8f),style=paint)
                    drawPath(Path().apply{moveTo(6f,19f);cubicTo(6f,11.7f,18f,11.7f,18f,19f);close()},color,style=paint)
                    for(x in listOf(4f,20f)){
                        drawCircle(color,2f,Offset(x,10f),style=paint)
                        val d=if(x==4f)1f else -1f
                        drawPath(Path().apply{moveTo(x,17.5f);lineTo(x-3*d,17.5f);quadraticBezierTo(x-3*d,14f,x+d,14f)},color,style=pen)
                    }
                }
                "Calls" -> drawPath(Path().apply{
                    moveTo(4.5f,2.6f);quadraticBezierTo(6.7f,1.3f,7.6f,3.2f)
                    lineTo(9.5f,7f);quadraticBezierTo(10f,8.2f,7.7f,10f)
                    quadraticBezierTo(9.3f,14.1f,14f,16.3f)
                    quadraticBezierTo(15.9f,13.9f,17f,14.5f);lineTo(20.8f,16.4f)
                    quadraticBezierTo(22.7f,17.2f,21.4f,19.5f)
                    cubicTo(17f,27.5f,-3.5f,7f,4.5f,2.6f);close()
                },color,style=paint)
                "video" -> {
                    drawRoundRect(color,Offset(1.8f,5.6f),Size(14f,12.8f),CornerRadius(3f),style=pen)
                    drawPath(Path().apply{moveTo(16f,10f);lineTo(22f,6.4f);lineTo(22f,17.6f);lineTo(16f,14f)},color,style=pen)
                }
                "camera" -> {
                    drawPath(Path().apply{
                        moveTo(5f,6.8f);lineTo(7.3f,6.8f);lineTo(9f,4.5f);lineTo(15f,4.5f)
                        lineTo(16.7f,6.8f);lineTo(19f,6.8f);quadraticBezierTo(22f,6.8f,22f,10f)
                        lineTo(22f,16.9f);quadraticBezierTo(22f,20f,19f,20f);lineTo(5f,20f)
                        quadraticBezierTo(2f,20f,2f,16.9f);lineTo(2f,10f);quadraticBezierTo(2f,6.8f,5f,6.8f);close()
                    },color,style=pen)
                    drawCircle(color,4.1f,Offset(12f,13.2f),style=pen)
                    drawCircle(color,.85f,Offset(18.7f,9.6f))
                }
                "sticker" -> {
                    drawPath(Path().apply{
                        moveTo(4f,16f);lineTo(4f,8f);quadraticBezierTo(4f,4f,8f,4f)
                        lineTo(16f,4f);quadraticBezierTo(20f,4f,20f,8f);lineTo(20f,13f)
                        quadraticBezierTo(20f,14.5f,18.8f,15.6f);lineTo(15.5f,19f)
                        quadraticBezierTo(14.6f,20f,13f,20f);lineTo(8f,20f);quadraticBezierTo(4f,20f,4f,16f)
                        moveTo(13.2f,20f);lineTo(13.2f,16.3f);quadraticBezierTo(13.2f,13.3f,16.3f,13.3f);lineTo(20f,13.3f)
                    },color,style=pen)
                }
                "mic" -> {
                    drawRoundRect(color,Offset(8.7f,2f),Size(6.6f,13f),CornerRadius(3.3f),style=pen)
                    drawArc(color,0f,180f,false,Offset(5.3f,5.2f),Size(13.4f,13.4f),style=pen)
                    line(12f,19f,12f,22f)
                }
                "You" -> {
                    drawCircle(color,10f,Offset(12f,12f),style=pen)
                    drawCircle(color,3.3f,Offset(12f,9.3f),style=paint)
                    drawPath(Path().apply{moveTo(5.5f,19f);cubicTo(6f,13.6f,18f,13.6f,18.5f,19f)},color,style=pen)
                }
            }
        }
    }
}
