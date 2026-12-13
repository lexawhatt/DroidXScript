package uz.droidxscript.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeMessageSizeTest {
    private val limit = BridgeProtocol.MAX_MESSAGE_BYTES

    @Test fun exactBoundaryUsesEncodedBytesForEveryWidth() {
        for (unit in listOf("a", "é", "水", "🚀", "aé水🚀")) {
            val bytes = unit.toByteArray().size
            val atLimit = unit.repeat(limit / bytes) + "x".repeat(limit % bytes)
            assertFalse(BridgeProtocol.exceedsMessageLimit(atLimit))
            assertTrue(BridgeProtocol.exceedsMessageLimit(atLimit + "x"))
        }
    }

    @Test fun shortcutsAgreeWithPlatformEncoder() {
        for (length in listOf(0, limit / 3, limit / 3 + 1, limit, limit + 1)) {
            for (char in listOf('x', '水', '\uD800', '\uDC00')) {
                val text = char.toString().repeat(length)
                assertEquals(text.toByteArray().size > limit, BridgeProtocol.exceedsMessageLimit(text))
            }
        }
    }
}
