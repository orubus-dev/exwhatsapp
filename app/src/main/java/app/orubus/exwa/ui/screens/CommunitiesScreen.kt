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

@Composable
fun CommunitiesScreen() {
    Column(Modifier.fillMaxSize()) {
        ExwaTopBar(
            title = "Communities",
            menuItems = listOf("New community" to {}, "Settings" to {})
        )
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text(
                    "exwa nation",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )
                Text(
                    "announcement hub · 3 groups",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 18.dp)
                )
                Spacer(Modifier.height(10.dp))
            }
            items(3) { i ->
                val names = listOf("announcements", "beta testers", "glass ui talk")
                val notes = listOf(
                    "v0.1.0 is live, OTA enabled",
                    "report crashes with logs",
                    "accent color requests go here"
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Avatar(names[i], accentIndex = i)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(names[i], fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onBackground)
                        Text(notes[i], fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
            item {
                EmptyState("Communities sync once you link your account.")
            }
        }
    }
}
