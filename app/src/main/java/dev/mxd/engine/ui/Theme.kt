package dev.mxd.engine.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mxd.engine.R

// A harbour at night: deep blue water, the warm yellow of the crane from the app's icon, and one
// clear colour for each project. Those colours always mean "this project", so nothing else uses them.
private val Night = Color(0xFF101A30)
private val Lamp = Color(0xFFFFC857)
private val Mist = Color(0xFFEDF1FB)

private val huesDark = listOf(0xFFFF8A70, 0xFF62B4FF, 0xFF5FD4A4, 0xFFC99BFF, 0xFFFF9CC2, 0xFF4CCBD6).map { Color(it) }
private val huesLight = listOf(0xFFD9553A, 0xFF1F7AD0, 0xFF1E9A6B, 0xFF8655D6, 0xFFCC4C85, 0xFF148A96).map { Color(it) }

/** Gives every project its own colour, the same one each time as long as there are enough. */
fun hueIndexes(names: List<String>, count: Int = huesDark.size): Map<String, Int> {
    val taken = mutableSetOf<Int>()
    return names.distinct().sorted().associateWith { n ->
        val first = Math.floorMod(n.hashCode(), count)
        val free = (0 until count).map { (first + it) % count }.firstOrNull { it !in taken } ?: first
        taken += free
        free
    }
}

@Composable
fun hue(index: Int) = (if (isSystemInDarkTheme()) huesDark else huesLight)[index]

private val darkColors = darkColorScheme(
    primary = Lamp, onPrimary = Color(0xFF2E2000), primaryContainer = Color(0xFF4B3A12), onPrimaryContainer = Color(0xFFFFE7B0),
    secondary = Color(0xFFB4C4EA), onSecondary = Night, secondaryContainer = Color(0xFF2B3C63), onSecondaryContainer = Mist,
    tertiary = Color(0xFF5FD4A4), onTertiary = Night,
    background = Night, onBackground = Mist, surface = Night, onSurface = Mist, onSurfaceVariant = Color(0xFFA3B0CE),
    surfaceVariant = Color(0xFF243456), surfaceContainerLowest = Color(0xFF0C1428), surfaceContainerLow = Color(0xFF17233F),
    surfaceContainer = Color(0xFF17233F), surfaceContainerHigh = Color(0xFF1E2C4D), surfaceContainerHighest = Color(0xFF283860),
    outline = Color(0xFF6679A3), outlineVariant = Color(0xFF2A3A5E),
    error = Color(0xFFFF9C8C), onError = Color(0xFF4A120A), errorContainer = Color(0xFF6B261B), onErrorContainer = Color(0xFFFFDAD3),
)

private val lightColors = lightColorScheme(
    primary = Color(0xFF213F80), onPrimary = Color.White, primaryContainer = Color(0xFFFFDC93), onPrimaryContainer = Color(0xFF2E2000),
    secondary = Color(0xFF465A8A), onSecondary = Color.White, secondaryContainer = Color(0xFFDCE4F7), onSecondaryContainer = Color(0xFF14203A),
    tertiary = Color(0xFF1E9A6B), onTertiary = Color.White,
    background = Color(0xFFF3F6FC), onBackground = Color(0xFF14203A), surface = Color(0xFFF3F6FC), onSurface = Color(0xFF14203A),
    onSurfaceVariant = Color(0xFF56648A), surfaceVariant = Color(0xFFDFE6F4), surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE8EDF8),
    surfaceContainerHighest = Color(0xFFDCE3F2), outline = Color(0xFF7A88AC), outlineVariant = Color(0xFFD3DBEC),
    error = Color(0xFFB3341F), onError = Color.White, errorContainer = Color(0xFFFFDAD3), onErrorContainer = Color(0xFF4A120A),
)

@OptIn(ExperimentalTextApi::class)
private val Instrument = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        Font(R.font.instrument_sans, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight), FontVariation.width(100f)))
    }
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) =
    TextStyle(fontFamily = Instrument, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

private val typography = Typography(
    displaySmall = type(34, 40, FontWeight.SemiBold, -0.6), headlineMedium = type(28, 34, FontWeight.SemiBold, -0.4),
    headlineSmall = type(24, 30, FontWeight.SemiBold, -0.3), titleLarge = type(20, 26, FontWeight.SemiBold, -0.1),
    titleMedium = type(17, 23, FontWeight.SemiBold), titleSmall = type(15, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 23), bodyMedium = type(14, 20), bodySmall = type(13, 18),
    labelLarge = type(15, 20, FontWeight.SemiBold), labelMedium = type(13, 17, FontWeight.Medium), labelSmall = type(12, 16, FontWeight.Medium),
)

@Composable
fun MxdTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) darkColors else lightColors, typography = typography,
    shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp),
        large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
    ),
    content = content,
)
