package de.ble1st.appstore.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val Violet80 = Color(0xFFE3D6FF)
private val Violet40 = Color(0xFF4A2E7A)
private val Ink90 = Color(0xFFF3F0F7)
private val Ink10 = Color(0xFF1A1522)

private val LightColors = lightColorScheme(
    primary = Color(0xFF6446A6),
    onPrimary = Color.White,
    primaryContainer = Violet80,
    onPrimaryContainer = Color(0xFF23004A),
    secondary = Color(0xFF615A6C),
    background = Ink90,
    surface = Ink90,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFCFBCFF),
    onPrimary = Violet40,
    primaryContainer = Color(0xFF4A2E7A),
    onPrimaryContainer = Violet80,
    secondary = Color(0xFFCBC2D6),
    background = Ink10,
    surface = Ink10,
)

/** Gleiche Begründung wie in Dateimanager/Galerie: [androidx.compose.material3.MaterialExpressiveTheme]
 * ist in material3 1.4.0 intern, daher wird der expressive Look über großzügigere Ecken-Radien
 * auf Basis der öffentlichen [MaterialTheme]-Composable nachgebildet. */
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun AppStoreTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = ExpressiveShapes,
        typography = AppStoreTypography,
        content = content,
    )
}
