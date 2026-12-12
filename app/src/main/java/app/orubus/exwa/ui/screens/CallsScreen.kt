package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.EmptyState
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.components.FilterChips
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
fun CallsScreen() {
    var filter by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Calls",
            menuItems = listOf("Call history" to {}, "Settings" to {})
        )
        FilterChips(listOf("All", "Missed", "Incoming", "Outgoing"), filter) { filter = it }
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(4) { i ->
                val names = listOf("Karina", "Orubus Dev", "Shyamsa", "Madhav")
                val missed = i == 2
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Avatar(names[i], accentIndex = i)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            names[i],
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = if (missed) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onBackground
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (missed) Icons.Filled.CallMissed
                                else if (i % 2 == 0) Icons.Filled.CallReceived else Icons.Filled.CallMade,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(14.dp)
                            )
                            Text(
                                if (missed) "missed" else if (i % 2 == 0) "incoming" else "outgoing",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        Icons.Filled.Videocam,
                        contentDescription = "video call",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            item { EmptyState("Calls sync once you link your account.") }
        }
    }
}
