package uk.mr_biz.fourpdfs.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * FAMILY-LOOK.md rule 1: Material 3 dynamic (wallpaper) colour, on by default and never
 * gated, with the mr-biz.uk palette as the fallback. The fallback is unreachable today
 * (dynamic colour needs API 31 and minSdk is 31) except through [useOwnColours], which a
 * later settings switch will drive. Do not simplify it away.
 */
private val FallbackDark = darkColorScheme(
    background = Color(0xFF0F172A),
    surface = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155),
    primary = Color(0xFF38BDF8),
)

private val FallbackLight = lightColorScheme(
    primary = Color(0xFF0284C7),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF94A3B8),
)

@Composable
fun FourPdfsTheme(
    useOwnColours: Boolean = false,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val dynamic = !useOwnColours && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scheme = when {
        dynamic && darkTheme -> dynamicDarkColorScheme(LocalContext.current)
        dynamic -> dynamicLightColorScheme(LocalContext.current)
        darkTheme -> FallbackDark
        else -> FallbackLight
    }
    // Rule 3: stock Material 3 type, no custom font.
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}
