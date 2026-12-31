package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionTargetPickerTest {
    @Test fun matchesBrandAndModelIgnoringCaseSpacingAndPunctuation() {
        assertTrue(targetMatches("春风 800-nk", "春风", "800NK 标准版"))
        assertTrue(targetMatches("800NK", "春风", "春风 800 NK Advanced"))
        assertTrue(targetMatches("九号", "九号", "5 寸仪表"))
        assertTrue(targetMatches("自定义 25", "", "自定义预设 2025"))
        assertFalse(targetMatches("800NK 标准", "春风", "800NK Advanced"))
        assertFalse(targetMatches("本田 150", "其他", "150"))
    }

    @Test fun recentTargetsAreDistinctAndRetainImportedIdentity() {
        val recent = updateRecentTargets(listOf("A", "profile:abc", "C"), "profile:abc")
        assertEquals(listOf("profile:abc", "A", "C"), recent)
        assertEquals(listOf("D", "profile:abc", "A"), updateRecentTargets(recent, "D"))
        assertEquals(recent, updateRecentTargets(recent, InstrumentModel.BROWSER.name))
        assertTrue(updateRecentTargets(listOf(""), InstrumentModel.BROWSER.name).isEmpty())
    }
}
