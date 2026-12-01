package pyrlyn.glass

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The sheet's scrim moved behind expect/actual when the Android target came: Android's DialogProperties has no
// scrimColor, so commonMain could not name it.
class SheetDialogTest {
    @Test
    fun skikoDialogDrawsTheScrimAndSpansTheWindow() {
        val properties = sheetDialogProperties(Color.Red)
        assertTrue(dialogDrawsScrim)
        assertEquals(Color.Red, properties.scrimColor)
        assertFalse(properties.usePlatformDefaultWidth)
    }
}
