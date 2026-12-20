package app.orubus.exwa.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.*
import app.orubus.exwa.R

internal val families=linkedMapOf(
    "System" to 0,
    "Poppins" to R.font.poppins,
    "Karla" to R.font.karla,
    "Quicksand" to R.font.quicksand,
    "Nunito" to R.font.nunito,
    "Manrope" to R.font.manrope,
    "Outfit" to R.font.outfit,
    "Space Grotesk" to R.font.spacegrotesk,
    "Barlow" to R.font.barlow,
    "IBM Plex Mono" to R.font.ibmplexmono,
    "Bitter" to R.font.bitter,
    "Playfair Display" to R.font.playfairdisplay,
    "Comfortaa" to R.font.comfortaa,
    "DM Serif Display" to R.font.dmserifdisplay,
    "Josefin Sans" to R.font.josefinsans
)
internal fun family(name:String):FontFamily =
    families[name]?.takeIf{it!=0}?.let {FontFamily(Font(it))} ?: FontFamily.Default

internal fun typography(name:String):Typography {
    val f=family(name)
    return Typography().run {
        copy(
            displayLarge=displayLarge.copy(fontFamily=f),
            displayMedium=displayMedium.copy(fontFamily=f),
            displaySmall=displaySmall.copy(fontFamily=f),
            headlineLarge=headlineLarge.copy(fontFamily=f),
            headlineMedium=headlineMedium.copy(fontFamily=f),
            headlineSmall=headlineSmall.copy(fontFamily=f),
            titleLarge=titleLarge.copy(fontFamily=f),
            titleMedium=titleMedium.copy(fontFamily=f),
            titleSmall=titleSmall.copy(fontFamily=f),
            bodyLarge=bodyLarge.copy(fontFamily=f),
            bodyMedium=bodyMedium.copy(fontFamily=f),
            bodySmall=bodySmall.copy(fontFamily=f),
            labelLarge=labelLarge.copy(fontFamily=f),
            labelMedium=labelMedium.copy(fontFamily=f),
            labelSmall=labelSmall.copy(fontFamily=f)
        )
    }
}
