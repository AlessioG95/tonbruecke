package de.tonbruecke.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Palette eines Feldrekorders: dunkles Gehaeuse, warme Lampenfarbe,
 * Signalrot nur fuer die Aufnahme.
 */
object Ton {
    val Chassis = Color(0xFF0E1116)
    val Panel = Color(0xFF171C24)
    val PanelEdge = Color(0xFF232A34)
    val Ink = Color(0xFFE9EDF2)
    val InkMuted = Color(0xFF8B96A5)
    val Lamp = Color(0xFFE8A33D)
    val Signal = Color(0xFFE2503F)
    val MeterLow = Color(0xFF4CC38A)
    val MeterMid = Color(0xFFE8A33D)
    val MeterHigh = Color(0xFFE2503F)
}

val Numerals = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Light,
    fontSize = 46.sp,
    letterSpacing = 2.sp
)

val Eyebrow = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 11.sp,
    letterSpacing = 2.sp
)

private val scheme = darkColorScheme(
    primary = Ton.Lamp,
    onPrimary = Ton.Chassis,
    secondary = Ton.MeterLow,
    background = Ton.Chassis,
    onBackground = Ton.Ink,
    surface = Ton.Panel,
    onSurface = Ton.Ink,
    surfaceVariant = Ton.PanelEdge,
    onSurfaceVariant = Ton.InkMuted,
    error = Ton.Signal
)

@Composable
fun TonbrueckeTheme(content: @Composable () -> Unit) {
    @Suppress("UNUSED_EXPRESSION")
    isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        content = content
    )
}
