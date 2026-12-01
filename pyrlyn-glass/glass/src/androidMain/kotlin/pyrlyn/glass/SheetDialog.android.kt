package pyrlyn.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties

internal actual fun sheetDialogProperties(scrim: Color): DialogProperties = DialogProperties(usePlatformDefaultWidth = false)

internal actual val dialogDrawsScrim: Boolean = false
