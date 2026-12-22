package com.example.jchat.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseVersionTest {
    @Test
    fun comparesNumericComponentsAndTrailingZeros() {
        assertEquals(1, compareReleaseVersions("v1.0.10", "1.0.9"))
        assertEquals(0, compareReleaseVersions("1.0", "v1.0.0"))
        assertEquals(-1, compareReleaseVersions("1.2.0", "1.10.0"))
    }

    @Test
    fun stableReleaseIsNewerThanItsPrerelease() {
        assertEquals(1, compareReleaseVersions("1.2.0", "1.2.0-rc.2"))
        assertEquals(-1, compareReleaseVersions("1.2.0-beta.2", "1.2.0-beta.10"))
    }

    @Test
    fun rejectsTagsThatAreNotVersions() {
        assertThrows(IllegalArgumentException::class.java) {
            compareReleaseVersions("latest", "1.0.0")
        }
    }
}
