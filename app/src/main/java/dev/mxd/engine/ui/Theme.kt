package dev.mxd.engine.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Colours come from a container yard: harbour-water blue, and the paint on the boxes.
private val Water = Color(0xFF102A33)
private val Deep = Color(0xFF0B2028)
private val Steel = Color(0xFF1B3D48)
private val Yellow = Color(0xFFE2B13C)
private val Foam = Color(0xFFE6EFEC)

/** Paint for the container blocks. Containers of one project share a colour. */
val Paints = listOf(
    Color(0xFF2F7F86), Color(0xFFA9523A), Color(0xFF3C5F96), Color(0xFF55794A), Color(0xFF8A5A86), Color(0xFF9A7426),
)

fun paintFor(name: String) = Paints[Math.floorMod(name.hashCode(), Paints.size)]

private val dark = darkColorScheme(
    primary = Yellow, onPrimary = Color(0xFF2B2000), primaryContainer = Color(0xFF5B4510), onPrimaryContainer = Color(0xFFFFE6A8),
    secondary = Color(0xFF8AC7C7), onSecondary = Deep, secondaryContainer = Color(0xFF28525E), onSecondaryContainer = Foam,
    background = Water, onBackground = Foam, surface = Water, onSurface = Foam, onSurfaceVariant = Color(0xFFA9C0C1),
    surfaceVariant = Steel, surfaceContainerLowest = Deep, surfaceContainerLow = Color(0xFF14323C), surfaceContainer = Color(0xFF173742),
    surfaceContainerHigh = Steel, surfaceContainerHighest = Color(0xFF234853), outline = Color(0xFF5D7F87), outlineVariant = Color(0xFF2C505B),
    error = Color(0xFFFF9780), onError = Color(0xFF48120A), errorContainer = Color(0xFF6E2A1C), onErrorContainer = Color(0xFFFFDAD1),
)

private val light = lightColorScheme(
    primary = Color(0xFF175A66), onPrimary = Color.White, primaryContainer = Color(0xFFF3D27E), onPrimaryContainer = Color(0xFF2B2000),
    secondary = Color(0xFF3C6A70), onSecondary = Color.White, secondaryContainer = Color(0xFFCBE3E3), onSecondaryContainer = Water,
    background = Color(0xFFEDF3F3), onBackground = Water, surface = Color(0xFFEDF3F3), onSurface = Water, onSurfaceVariant = Color(0xFF45616A),
    surfaceVariant = Color(0xFFD6E3E4), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFE5EEEE), surfaceContainer = Color(0xFFDEE9EA),
    surfaceContainerHigh = Color(0xFFD6E3E4), surfaceContainerHighest = Color(0xFFCCDCDE), outline = Color(0xFF6C868D), outlineVariant = Color(0xFFB9CCCF),
    error = Color(0xFFA83A22), onError = Color.White, errorContainer = Color(0xFFFFDAD1), onErrorContainer = Color(0xFF48120A),
)

@Composable
fun MxdTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) dark else light,
    shapes = Shapes(small = RoundedCornerShape(4.dp), medium = RoundedCornerShape(6.dp), large = RoundedCornerShape(10.dp)),
    content = content,
)
