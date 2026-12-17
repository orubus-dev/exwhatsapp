package app.orubus.exwa.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.R
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.glass.ExwaGlass
import app.orubus.exwa.glass.GlassButton
import app.orubus.exwa.glass.glassPanel
import app.orubus.exwa.glass.liquidSheen
import kotlinx.coroutines.launch

/**
 * The setup wizard: one decision — how exwa should look.
 * Material UI or Liquid Glass. Changeable later in You → Appearance.
 */
@Composable
fun SetupWizardScreen(prefs: ExwaPrefs, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var choice by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.background,
                MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), MaterialTheme.colorScheme.background)))
            .statusBarsPadding().navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(22.dp)
                .fillMaxWidth()
                .glassPanel(RoundedCornerShape(ExwaGlass.radiusSheet), dark = true, intensity = 0.8f)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.48f), RoundedCornerShape(ExwaGlass.radiusSheet))
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.logo_full),
                contentDescription = "exwa",
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Welcome to exwa",
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "Pick your look. Change it anytime.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StyleCard(
                    modifier = Modifier.weight(1f),
                    title = "Material",
                    subtitle = "Clean Android",
                    selected = choice == "material",
                    onClick = { choice = "material" },
                    preview = { previewMaterial() }
                )
                StyleCard(
                    modifier = Modifier.weight(1f),
                    title = "Liquid Glass",
                    subtitle = "Frost and sheen",
                    selected = choice == "glass",
                    onClick = { choice = "glass" },
                    preview = { previewGlass() }
                )
            }

            Spacer(Modifier.height(18.dp))
            GlassButton(
                label = if (choice == null) "Select a style" else "Continue",
                enabled = choice != null,
                onClick = {
                    scope.launch {
                        prefs.setUiMode(choice ?: "glass")
                        prefs.setWizardDone()
                        onDone()
                    }
                }
            )
        }
    }
}

@Composable
private fun StyleCard(
    modifier: Modifier,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    preview: @Composable () -> Unit
) {
    Column(
        modifier
            .clip(RoundedCornerShape(ExwaGlass.radiusPanel))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .then(
                if (selected) Modifier.border(
                    1.6.dp,
                    MaterialTheme.colorScheme.primary,
                    RoundedCornerShape(ExwaGlass.radiusPanel)
                ) else Modifier
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(92.dp)
                .clip(RoundedCornerShape(ExwaGlass.radiusRow)),
            contentAlignment = Alignment.Center
        ) {
            preview()
        }
        Spacer(Modifier.height(10.dp))
        Text(
            title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            subtitle,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun previewMaterial() {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
    }
}

@Composable
private fun previewGlass() {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF12203A), Color(0xFF0A0D12))
                )
            )
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .glassPanel(RoundedCornerShape(ExwaGlass.radiusRow), dark = true)
                .liquidSheen(true)
                .padding(10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

/** Small flat-card surface used by screens while in Material UI mode. */
@Composable
fun materialPanel(shape: Shape = RoundedCornerShape(ExwaGlass.radiusPanel)): Modifier =
    Modifier
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
