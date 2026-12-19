package app.orubus.exwa.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.orubus.exwa.R

// Style and wallpaper are independent. An explicit chat photo always takes priority.
enum class CollectionStyle(val key:String,val title:String,val image:Int,val accent:Accent,val corner:Int,val summary:String) {
    TIDE("tide","Nocturne",R.drawable.wall_nocturne,Accent.AQUA,19,"Bioluminescent surf · compact dock"),
    SUN("sun","Golden Hour",R.drawable.wall_golden_hour,Accent.GOLD,9,"Lagos at dusk · serif headlines"),
    IRIS("iris","Iris",R.drawable.wall_iris,Accent.LAVENDER,24,"Sculpted glass · floating controls");
    companion object {
        fun find(id:String?)=entries.firstOrNull{it.key==id}
        fun backdrop(style:CollectionStyle?,wall:String,override:String,photo:String):CollectionStyle? {
            if(photo.startsWith("content://"))return null
            val name=override.ifBlank{wall}
            if(name=="Default" || name.isBlank())return style
            return entries.firstOrNull{it.title==name}
        }
    }
    fun palette(dark:Boolean):Pal {
        val p=palFor(dark)
        val ink=when(this) {
            TIDE -> if(dark)Color(0xff06131f) else Color(0xffeef7fa)
            SUN -> if(dark)Color(0xff221612) else Color(0xfffff5e6)
            IRIS -> if(dark)Color(0xff190e21) else Color(0xfff9f2fc)
        }
        val tint=when(this){
            TIDE -> Color(0xff45dafa)
            SUN -> Color(0xffff9948)
            IRIS -> Color(0xffca91ff)
        }
        fun toned(amount:Float)=lerp(ink,tint,amount)
        return p.copy(bg=ink,surface=if(dark)toned(.055f) else Color.White,
            pill=toned(if(dark).11f else .13f),surfaceHi=toned(.12f),rowPressed=toned(.15f),
            divider=toned(if(dark).16f else .29f),outline=toned(.24f),
            textDim=lerp(p.textDim,if(dark)Color.White else Color.Black,.17f),
            bubbleIn=if(dark)toned(.115f) else Color.White,bubbleOut=toned(if(dark).29f else .25f))
    }
}
val LocalCollection=staticCompositionLocalOf<CollectionStyle?>{null}
