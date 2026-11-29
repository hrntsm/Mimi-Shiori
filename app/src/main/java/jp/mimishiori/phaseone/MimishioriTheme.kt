package jp.mimishiori.phaseone

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.colorResource

@Composable
internal fun MimishioriTheme(content: @Composable () -> Unit) {
    val paper = colorResource(R.color.mimishiori_paper)
    val surface = colorResource(R.color.mimishiori_surface)
    val white = colorResource(R.color.mimishiori_white)
    val draft = colorResource(R.color.mimishiori_draft)
    val ink = colorResource(R.color.mimishiori_ink)
    val muted = colorResource(R.color.mimishiori_muted)
    val navy = colorResource(R.color.mimishiori_navy)
    val deepNavy = colorResource(R.color.mimishiori_deep_navy)
    val blue = colorResource(R.color.mimishiori_blue)
    val blueSoft = colorResource(R.color.mimishiori_blue_soft)
    val error = colorResource(R.color.mimishiori_error)
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = navy,
            onPrimary = white,
            primaryContainer = blueSoft,
            onPrimaryContainer = deepNavy,
            inversePrimary = blueSoft,
            secondary = blue,
            onSecondary = white,
            secondaryContainer = surface,
            onSecondaryContainer = ink,
            tertiary = deepNavy,
            onTertiary = white,
            tertiaryContainer = blueSoft,
            onTertiaryContainer = deepNavy,
            background = paper,
            onBackground = ink,
            surface = surface,
            onSurface = ink,
            surfaceVariant = draft,
            onSurfaceVariant = muted,
            surfaceTint = navy,
            inverseSurface = ink,
            inverseOnSurface = paper,
            error = error,
            onError = white,
            errorContainer = colorResource(R.color.mimishiori_error_soft),
            onErrorContainer = error,
            outline = muted,
            outlineVariant = colorResource(R.color.mimishiori_line),
            scrim = ink,
            surfaceBright = surface,
            surfaceDim = draft,
            surfaceContainer = paper,
            surfaceContainerLow = surface,
            surfaceContainerHigh = surface,
            surfaceContainerLowest = white,
            surfaceContainerHighest = draft,
        ),
        content = content,
    )
}
