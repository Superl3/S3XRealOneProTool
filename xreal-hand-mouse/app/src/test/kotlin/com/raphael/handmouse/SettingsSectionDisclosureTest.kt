package com.raphael.handmouse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSectionDisclosureTest {
    @Test fun collapseAndExpandRestoreOnlyOriginalVisibility() {
        val s = SettingsSectionDisclosure<String>()
        val initial = linkedMapOf("switch" to true, "slider" to true, "hidden" to false)
        val hidden = s.change(false, initial)
        assertFalse(s.expanded)
        assertEquals(mapOf("switch" to false, "slider" to false, "hidden" to false), hidden)
        assertEquals(initial, s.change(true, hidden))
        assertTrue(s.expanded)
    }

    @Test fun repeatedNoOpDoesNotOverwriteSavedVisibility() {
        val s = SettingsSectionDisclosure<String>()
        val visible = mapOf("setting" to true)
        val hidden = s.change(false, visible)
        assertTrue(s.change(false, hidden).isEmpty())
        assertEquals(visible, s.change(true, hidden))
        assertTrue(s.change(true, visible).isEmpty())
    }

    @Test fun nestedSectionStateSurvivesParentClose() {
        val outer = SettingsSectionDisclosure<String>()
        val inner = SettingsSectionDisclosure<String>()
        val inside = mapOf("advanced_slider" to true)
        val innerHidden = inner.change(false, inside)
        val outerVisible = mapOf("tracking" to true, "advanced_header" to true)
        val outerHidden = outer.change(false, outerVisible)
        assertEquals(outerVisible, outer.change(true, outerHidden))
        assertFalse(inner.expanded)
        assertEquals(inside, inner.change(true, innerHidden))
    }

    @Test fun unrelatedSectionsStayIndependent() {
        val a = SettingsSectionDisclosure<String>()
        val b = SettingsSectionDisclosure<String>()
        a.change(false, mapOf("one" to true))
        assertFalse(a.expanded)
        assertTrue(b.expanded)
    }
}
