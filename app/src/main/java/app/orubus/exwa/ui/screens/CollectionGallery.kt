package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import app.orubus.exwa.ui.theme.*
import coil.compose.AsyncImage

@Composable
internal fun CollectionGallery(selected:String,wallOnly:Boolean=false,choose:(String)->Unit){
    val p=LocalPal.current
    val accent=MaterialTheme.colorScheme.primary
    val scope=rememberScrollState()
    val wide=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val cell=if(wallOnly)136.dp else ((wide-65)*.45f).coerceIn(134f,172f).dp
    val density=androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(selected,cell){
        val pos=CollectionStyle.entries.indexOfFirst{if(wallOnly)it.title==selected else it.key==selected}
        if(pos>=0) scope.scrollTo(with(density){((cell+10.dp)*pos).roundToPx()})
    }
    Column(Modifier.fillMaxWidth().padding(vertical=12.dp)){
        if(!wallOnly)Text("Signature themes",Modifier.padding(start=14.dp,bottom=9.dp),fontSize=15.sp,
            fontWeight=FontWeight.SemiBold,color=p.text)
        Row(Modifier.fillMaxWidth().horizontalScroll(scope).padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            for(style in CollectionStyle.entries){
                val key=if(wallOnly)style.title else style.key
                val active=selected==key
                val colors=style.palette(p.dark)
                val frame=RoundedCornerShape(21.dp)
                Column(Modifier.width(cell).clip(frame)
                    .background(p.surface).border(if(active)2.dp else 1.dp,if(active)accent else p.divider,frame)
                    .clickable(role=Role.RadioButton){choose(key)}.semantics{this.selected=active}
                    .padding(5.dp)){
                    Box(Modifier.fillMaxWidth().height(if(wallOnly)176.dp else 159.dp).clip(RoundedCornerShape(17.dp)).background(colors.bg)){
                        AsyncImage(style.image,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                        if(!wallOnly){
                            Column(Modifier.fillMaxSize().padding(10.dp),verticalArrangement=Arrangement.Center){
                                val shape=RoundedCornerShape((style.corner/2).dp)
                                Box(Modifier.fillMaxWidth(.56f).height(24.dp).background(colors.bubbleIn,shape).padding(7.dp)){
                                    Box(Modifier.fillMaxWidth(.76f).height(3.dp).align(Alignment.CenterStart).background(colors.textDim.copy(.68f),CircleShape))
                                }
                                Spacer(Modifier.height(5.dp))
                                Column(Modifier.align(Alignment.End).fillMaxWidth(.72f).background(colors.bubbleOut,shape).padding(9.dp)){
                                    Box(Modifier.fillMaxWidth().height(3.dp).background(colors.text.copy(.54f),CircleShape))
                                    Spacer(Modifier.height(4.dp))
                                    Box(Modifier.fillMaxWidth(.63f).height(3.dp).background(colors.text.copy(.54f),CircleShape))
                                }
                            }
                            Row(Modifier.align(Alignment.BottomCenter).padding(9.dp).fillMaxWidth()
                                .background(colors.bg.copy(.93f),RoundedCornerShape(if(style==CollectionStyle.SUN)4.dp else 12.dp))
                                .padding(7.dp),horizontalArrangement=Arrangement.SpaceAround){
                                repeat(5){n->Box(Modifier.size(if(n==0)15.dp else 6.dp,6.dp)
                                    .background(if(n==0)style.accent.primary else colors.textDim,CircleShape))}
                            }
                        }
                        if(active)Icon(Icons.Filled.Check,"Selected",Modifier.align(Alignment.TopEnd).padding(7.dp)
                            .background(accent,CircleShape).size(24.dp).padding(4.dp),tint=MaterialTheme.colorScheme.onPrimary)
                    }
                    Text(style.title,Modifier.padding(start=7.dp,top=8.dp,end=5.dp,bottom=5.dp),
                        fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=p.text,
                        fontFamily=if(style==CollectionStyle.SUN)FontFamily.Serif else FontFamily.Default)
                    if(!wallOnly)Text(style.summary,Modifier.padding(start=7.dp,end=6.dp,bottom=8.dp),
                        fontSize=12.sp,lineHeight=16.sp,color=p.textDim,minLines=2)
                }
            }
        }
    }
}
