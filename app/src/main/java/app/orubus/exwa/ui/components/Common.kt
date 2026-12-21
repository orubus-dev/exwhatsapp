package app.orubus.exwa.ui.components

import app.orubus.exwa.glass.headerIcon

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.ui.theme.LocalPal

private val avatarPalettes = listOf(
        listOf(0xFF8FA3BC, 0xFFC9D6E3),
        listOf(0xFF6474C9, 0xFF8B9CFF),
        listOf(0xFF58B39A, 0xFF7FE0C3),
        listOf(0xFFC96A45, 0xFFFF8A5B),
        listOf(0xFFC96B7D, 0xFFFF8FA3)
    )

private val avatarSeparators=setOf("·","•","-","|")
private val avatarSpaces=Regex("\\s+")

// A fixed-size avatar is an icon. Keep its monogram inside the circle even
// when accessible text scales the adjacent display name to several lines.
internal fun avatarInitials(name:String,limit:Int=2):String {
    val parts=name.trim().splitToSequence(avatarSpaces)
        .filter{it.isNotEmpty() && it !in avatarSeparators}.take(limit)
    val breaks=android.icu.text.BreakIterator.getCharacterInstance()
    return parts.joinToString(""){word->
        val text=word.uppercase()
        breaks.setText(text)
        text.substring(0,breaks.next())
    }.ifEmpty{"#"}
}

@Composable
fun Avatar(name: String, size: Dp = 52.dp, accentIndex: Int = 0, imageUrl: String? = null) {
    val p = avatarPalettes[Math.floorMod(accentIndex, avatarPalettes.size)]
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(
                        androidx.compose.ui.graphics.Color(p.first()),
                        androidx.compose.ui.graphics.Color(p.last())
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        if (name.startsWith("+") || name.startsWith("Contact ·")) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Person, null,
                tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(size * .58f))
        } else {
            val initials=remember(name){avatarInitials(name)}
            val density=androidx.compose.ui.platform.LocalDensity.current
            Text(initials, color = androidx.compose.ui.graphics.Color(0xFF0A0D12),
                fontWeight=FontWeight.Bold, maxLines=1, softWrap=false,
                lineHeight=with(density){(size * .46f).toSp()},
                fontSize=with(density){(size / 3f).toSp()})
        }
        if (!imageUrl.isNullOrBlank()) {
            coil.compose.AsyncImage(
                model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(imageUrl).diskCachePolicy(coil.request.CachePolicy.DISABLED).build(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop
            )
        }
    }
}

@Composable
fun ExwaTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    menuItems: List<Pair<String, () -> Unit>> = emptyList()
) {
    var menuOpen by remember { mutableStateOf(false) }
    val lens=if(onSettings!=null && onBack==null)app.orubus.exwa.ui.screens.chatNotchGap() else 0.dp
    val titleMax=(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp-lens)/2-22.dp
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = if(lens>0.dp)2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBackIosNew, "Back", Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onBackground)
            }
        }
        Column(if(lens>0.dp)Modifier.widthIn(max=titleMax) else Modifier.weight(1f)) {
            Text(
                title, maxLines=if(lens>0.dp)1 else Int.MAX_VALUE, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
                fontSize=if(lens>0.dp)26.sp else if(onSettings!=null) 32.sp else 21.sp, lineHeight=if(onSettings!=null) 38.sp else 27.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if(lens>0.dp)Spacer(Modifier.weight(1f))
        if (onSettings != null) {
            IconButton(onClick = onSettings,modifier=Modifier.headerIcon()) { Icon(Icons.Filled.Settings, "Settings", tint = MaterialTheme.colorScheme.onBackground) }
        }
        if (menuItems.isNotEmpty()) {
            Box {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "menu",
                    modifier = Modifier
                        .size(24.dp)
                        .combinedClickableCompat(onClick = { menuOpen = true }),
                    tint = MaterialTheme.colorScheme.onBackground
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    menuItems.forEach { (label, action) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                menuOpen = false
                                action()
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick)

@Composable
fun FilterChips(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        options.forEachIndexed { i, label ->
            val sel = i == selected
            val shape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .clip(shape)
                    .background(
                        if (sel) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        else LocalPal.current.pill,
                        shape
                    )
                    .combinedClickableCompat(onClick = { onSelect(i) })
                    .padding(horizontal = 9.dp, vertical = 7.dp)
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (sel) LocalPal.current.text
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun EmptyState(text: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
