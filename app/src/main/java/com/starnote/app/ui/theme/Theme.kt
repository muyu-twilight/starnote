package com.starnote.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.starnote.app.model.NoteStatus

private val LightColors = lightColorScheme(
    primary = Color(0xFF7A5A2E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE7C2),
    onPrimaryContainer = Color(0xFF2A1800),
    secondary = Color(0xFF6B5B45),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF0E0C8),
    onSecondaryContainer = Color(0xFF251A0A),
    background = Color(0xFFEFEAE1),
    onBackground = Color(0xFF1F1B16),
    surface = Color(0xFFEFEAE1),
    onSurface = Color(0xFF1F1B16),
    surfaceVariant = Color(0xFFEAE2D5),
    onSurfaceVariant = Color(0xFF4E4538),
    outline = Color(0xFF7F7566),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFE8C07A),
    onPrimary = Color(0xFF3E2E12),
    primaryContainer = Color(0xFF5A4424),
    onPrimaryContainer = Color(0xFFFFDDA3),
    secondary = Color(0xFFD4C4A8),
    onSecondary = Color(0xFF3A2F1E),
    secondaryContainer = Color(0xFF524636),
    onSecondaryContainer = Color(0xFFF0E0C8),
    background = Color(0xFF121212),
    onBackground = Color(0xFFE6E0D6),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFE6E0D6),
    surfaceVariant = Color(0xFF24221E),
    onSurfaceVariant = Color(0xFFD1C7B8),
    outline = Color(0xFF9A8F80),
    error = Color(0xFFFFB4AB),
)

@Composable
fun StarNoteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}

/** 需求第 10 节的卡片底色、逾期红字与星星配色。 */
object StarColors {
    fun cardBackground(status: NoteStatus, overdue: Boolean, dark: Boolean): Color = when {
        overdue && status == NoteStatus.TODO -> if (dark) Color(0xFF4A341C) else Color(0xFFFFE0B2)
        status == NoteStatus.TODO -> if (dark) Color(0xFF2E2A22) else Color(0xFFFAF6EC)
        status == NoteStatus.DONE -> if (dark) Color(0xFF203128) else Color(0xFFE6F4EA)
        else -> if (dark) Color(0xFF2B2B2B) else Color(0xFFEEEEEE)
    }

    fun trashBackground(dark: Boolean): Color = if (dark) Color(0xFF2B2B2B) else Color(0xFFEEEEEE)

    fun overdueDeadline(dark: Boolean): Color = if (dark) Color(0xFFFF8A80) else Color(0xFFE53935)

    fun starFilled(dark: Boolean): Color = if (dark) Color(0xFFFFD27D) else Color(0xFFF2A900)

    fun starEmpty(dark: Boolean): Color = if (dark) Color(0xFF7A756C) else Color(0xFFBDBDBD)
}
