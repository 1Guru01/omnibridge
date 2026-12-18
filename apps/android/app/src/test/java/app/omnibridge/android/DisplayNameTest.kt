package app.omnibridge.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayNameTest {
    @Test fun trimsNameAndRejectsEmptyValues() {
        assertEquals("My phone", displayName("  My phone  "))
        assertNull(displayName(""))
        assertNull(displayName("    "))
    }

    @Test fun rejectsControlCharacters() {
        assertNull(displayName("Home\nphone"))
        assertNull(displayName("Phone\t"))
    }

    @Test fun countsUnicodeCodePoints() {
        val name = "📱".repeat(32)
        assertEquals(name, displayName(name))
        assertNull(displayName(name + "A"))
    }
}
