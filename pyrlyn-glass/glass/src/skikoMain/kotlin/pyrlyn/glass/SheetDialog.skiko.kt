package pyrlyn.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties

internal actual fun sheetDialogProperties(scrim: Color): DialogProperties = DialogProperties(usePlatformDefaultWidth = false, scrimColor = scrim)

internal actual val dialogDrawsScrim: Boolean = true
