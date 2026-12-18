package com.pixelkarma.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class LensNamesTest {
    @Test
    fun distinguishesWiderAndLongerLensesAndUsesTheDeviceIdentifierWhenUnknown() {
        assertEquals("Ultra-Wide", rearLensName(0.5f, "2"))
        assertEquals("Wide", rearLensName(0.8f, "3"))
        assertEquals("Normal", rearLensName(1f, "0"))
        assertEquals("Telephoto", rearLensName(2f, "4"))
        assertEquals("Camera 5", rearLensName(null, "5"))
        assertEquals("USB Camera", rearLensName(null, "USB Camera"))
    }

    @Test
    fun duplicatesHaveUniqueLabelsWithoutRenamingDistinctChoices() {
        assertEquals(
            mapOf("0" to "Normal", "2" to "Telephoto (2)", "3" to "Telephoto (3)"),
            distinctLensNames(mapOf("0" to "Normal", "2" to "Telephoto", "3" to "Telephoto")),
        )
    }
}
