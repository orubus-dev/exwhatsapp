package app.orubus.exwa

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.notify.NotificationEngine
import app.orubus.exwa.ui.screens.BrandScreen
import app.orubus.exwa.ui.screens.ChatScreen
import app.orubus.exwa.ui.screens.ChatsScreen
import app.orubus.exwa.ui.screens.CommunitiesScreen
import app.orubus.exwa.ui.screens.CallsScreen
import app.orubus.exwa.ui.screens.PairScreen
import app.orubus.exwa.ui.screens.SetupWizardScreen
import app.orubus.exwa.ui.screens.UpdatesScreen
import app.orubus.exwa.ui.screens.YouScreen
import app.orubus.ui.glass.OrubusGlassRoot
import app.orubus.exwa.ui.theme.Accent
import app.orubus.exwa.ui.theme.ExwaTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val prefs = ExwaPrefs(this)
        NotificationEngine.start(this, prefs)
        setContent {
            val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "blurple")
            val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
            val linked by prefs.linked.collectAsStateWithLifecycle(initialValue = false)
            val wizardDone by prefs.wizardDone.collectAsStateWithLifecycle(initialValue = true)
            val uiMode by prefs.uiMode.collectAsStateWithLifecycle(initialValue = "glass")

            ExwaTheme(accent = Accent.byId(accentId), darkMode = darkMode) {
                Root(
                    linked = linked,
                    wizardDone = wizardDone,
                    uiMode = uiMode,
                    prefs = prefs
                )
            }
        }
    }
}

@Composable
private fun Root(linked: Boolean, wizardDone: Boolean, uiMode: String, prefs: ExwaPrefs) {
    var showBrand by remember { mutableStateOf(true) }
    val ctx = LocalContext.current

    LaunchedEffect(Unit) {
        // always-on engine: start as early as possible
        runCatching {
            androidx.core.content.ContextCompat.startForegroundService(
                ctx, Intent(ctx, ExEngineService::class.java)
            )
        }
        delay(1400)
        showBrand = false
    }

    // the glass engine of the whole app — every glassPanel below refracts
    // the real backdrop through the Orubus UI library
    OrubusGlassRoot(modifier = Modifier.fillMaxSize()) {
        when {
            showBrand -> BrandScreen()
            !wizardDone -> SetupWizardScreen(prefs = prefs, onDone = { /* recomposed via prefs */ })
            !linked -> PairScreen(prefs = prefs)
            else -> MainNav(prefs = prefs, uiMode = uiMode)
        }
    }
}

@Composable
private fun MainNav(prefs: ExwaPrefs, uiMode: String) {
    // the app resumes on the tab the user left — part of the exit snapshot
    val savedTab by prefs.uiTab.collectAsStateWithLifecycle(initialValue = 0)
    var current by remember { mutableStateOf(0) }
    var restoredTab by remember { mutableStateOf(false) }
    var openChatId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(savedTab) {
        if (!restoredTab) {
            current = savedTab.coerceIn(0, 4)
            restoredTab = true
        }
    }

    val accentId by prefs.accent.collectAsStateWithLifecycle(initialValue = "blurple")
    val darkMode by prefs.darkMode.collectAsStateWithLifecycle(initialValue = "dark")
    val glass = uiMode != "material"

    // snapshot: remember the tab for the next launch
    LaunchedEffect(current) {
        if (restoredTab) prefs.setUiTab(current)
    }

    val tabs = listOf(
        TabSpec("Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
        TabSpec("Updates", Icons.Filled.Update, Icons.Outlined.Update),
        TabSpec("Communities", Icons.Filled.Groups, Icons.Outlined.Groups),
        TabSpec("Calls", Icons.Filled.Phone, Icons.Outlined.Phone),
        TabSpec("You", Icons.Filled.Person, Icons.Outlined.Person)
    )

    val screen: @Composable (Int) -> Unit = { idx ->
        when (idx) {
            0 -> ChatsScreen(openChat = { openChatId = it })
            1 -> UpdatesScreen(prefs)
            2 -> CommunitiesScreen()
            3 -> CallsScreen()
            else -> YouScreen(prefs = prefs)
        }
    }

    val inChat = openChatId != null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!inChat) {
                val barShape = if (glass) RoundedCornerShape(ExwaGlass.radiusSheet)
                               else RoundedCornerShape(0.dp)
                val barModifier = if (glass) {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .glassPanel(barShape, dark = darkMode != "light")
                } else {
                    Modifier.fillMaxWidth()
                }
                Box(barModifier) {
                    NavigationBar(
                        containerColor = Color.Transparent,
                        tonalElevation = 0.dp
                    ) {
                        tabs.forEachIndexed { i, tab ->
                            NavigationBarItem(
                                selected = current == i,
                                onClick = { current = i },
                                icon = {
                                    Icon(
                                        if (current == i) tab.filled else tab.outlined,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label, fontSize = 10.sp, fontWeight = FontWeight.Medium) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceVariant,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            if (inChat) {
                ChatScreen(chatId = openChatId ?: "", prefs = prefs, onBack = { openChatId = null })
            } else {
                screen(current)
            }
        }
    }
}

private data class TabSpec(
    val label: String,
    val filled: ImageVector,
    val outlined: ImageVector
)
