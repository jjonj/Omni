package com.omni.sync.ui.theme

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import omni.ui.OmniColorScheme
import omni.ui.OmniColors
import omni.ui.OmniTheme

/**
 * App-wide theme. Delegates to OmniUI (dark, ember accent) so every screen gets the shared look.
 * darkTheme/dynamicColor are kept for call-site compatibility but ignored: OmniUI is dark-only, no dynamic color.
 * While disconnected from the Hub the background takes a dark red tint as a status cue.
 */
@Composable
fun OmniSyncTheme(
    darkTheme: Boolean = true,
    isConnected: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (isConnected) OmniColorScheme else OmniColorScheme.copy(
        background = DisconnectedBackground,
        surface = DisconnectedBackground,
    )
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            window.navigationBarColor = OmniColors.Surface.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    OmniTheme(colorScheme = colorScheme, content = content)
}
