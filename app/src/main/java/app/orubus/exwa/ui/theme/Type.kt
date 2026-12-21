package app.orubus.exwa.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.*
import app.orubus.exwa.R

internal val families=linkedMapOf(
    "System" to 0,
    "Bellota" to R.font.bellota,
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
// Several of the packaged variable fonts default to a very thin weight
// (100 or 200). Define the actual body, label and heading faces and reuse
// their descriptors in the appearance preview, message rows and typography.
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun bundledFamily(id: Int): FontFamily {
    val ceiling = when (id) {
        R.font.bitter, R.font.outfit, R.font.playfairdisplay -> 900
        R.font.nunito, R.font.karla, R.font.manrope -> 800
        R.font.comfortaa, R.font.josefinsans, R.font.quicksand, R.font.spacegrotesk -> 700
        else -> return FontFamily(Font(id))
    }
    val faces = (400..ceiling step 100).map { w ->
        Font(resId = id, weight = FontWeight(w),
            loadingStrategy = FontLoadingStrategy.Blocking,
            variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    }
    return FontFamily(*faces.toTypedArray())
}

private val typefaces by lazy {
    families.mapValues { (_, id) -> if (id == 0) FontFamily.Default else bundledFamily(id) }
}

internal fun family(name:String):FontFamily = typefaces[name] ?: FontFamily.Default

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
