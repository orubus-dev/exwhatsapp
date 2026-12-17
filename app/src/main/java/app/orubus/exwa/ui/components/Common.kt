package app.orubus.exwa.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.ui.theme.LocalPal

@Composable
fun Avatar(name: String, size: Dp = 52.dp, accentIndex: Int = 0, imageUrl: String? = null) {
    val palettes = listOf(
        listOf(0xFF8FA3BC, 0xFFC9D6E3),
        listOf(0xFF6474C9, 0xFF8B9CFF),
        listOf(0xFF58B39A, 0xFF7FE0C3),
        listOf(0xFFC96A45, 0xFFFF8A5B),
        listOf(0xFFC96B7D, 0xFFFF8FA3)
    )
    val p = palettes[accentIndex % palettes.size]
    val initials = name.trim().take(2).ifEmpty { "#" }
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
        // the REAL picture when the session knows one — the account's actual
        // WhatsApp avatar, cached by Coil; initials only as the fallback
        if (!imageUrl.isNullOrBlank()) {
            coil.compose.AsyncImage(
                model = imageUrl,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop
            )
        } else {
            Text(
                initials.uppercase(),
                color = androidx.compose.ui.graphics.Color(0xFF0A0D12),
                fontWeight = FontWeight.Bold,
                fontSize = (size.value / 3).sp
            )
        }
    }
}

@Composable
fun ExwaTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    menuItems: List<Pair<String, () -> Unit>> = emptyList()
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            Icon(
                Icons.Filled.ArrowBackIosNew,
                contentDescription = "back",
                modifier = Modifier
                    .size(20.dp)
                    .padding(end = 4.dp)
                    .combinedClickableCompat(onClick = onBack),
                tint = MaterialTheme.colorScheme.onBackground
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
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
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEachIndexed { i, label ->
            val sel = i == selected
            val shape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .clip(shape)
                    .background(
                        if (sel) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
                        shape
                    )
                    .glassPanel(
                        shape,
                        dark = LocalPal.current.dark,
                        intensity = if (sel) 0.78f else 0.48f,
                        blur = 10.dp,
                        edgeWidth = 7.dp,
                        distort = 5.dp
                    )
                    .combinedClickableCompat(onClick = { onSelect(i) })
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.primary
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
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
