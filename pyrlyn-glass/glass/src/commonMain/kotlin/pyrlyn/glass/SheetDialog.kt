package pyrlyn.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties

/**
 * The properties of a sheet's full-window dialog. Skiko platforms (desktop, web, iOS) let the dialog draw [scrim];
 * Android's DialogProperties has no scrim colour, so there [Sheet] paints it itself ([dialogDrawsScrim] is false).
 */
internal expect fun sheetDialogProperties(scrim: Color): DialogProperties

/** Whether [sheetDialogProperties] makes the dialog draw the scrim, so [Sheet] must not paint it again. */
internal expect val dialogDrawsScrim: Boolean
