package com.raphael.handmouse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreferenceInfoRowWidthTest {
    private fun child(width: Int, weight: Float = 0f) = PreferenceInfoRowWidth.Child(width,weight)

    @Test fun seekbarMatchParentReservesButtonWidth() {
        assertEquals(1,PreferenceInfoRowWidth.plan(listOf(child(-2),child(-1),child(-2))))
    }

    @Test fun standardSwitchKeepsWeightedContent() {
        assertEquals(-1,PreferenceInfoRowWidth.plan(listOf(child(-2),child(0,1f),child(-2))))
    }

    @Test fun unsupportedOrCompetingContentRetainsSummary() {
        assertNull(PreferenceInfoRowWidth.plan(listOf(child(-1),child(-1))))
        assertNull(PreferenceInfoRowWidth.plan(listOf(child(-1),child(0,1f))))
        assertNull(PreferenceInfoRowWidth.plan(listOf(child(-2),child(-2))))
        assertNull(PreferenceInfoRowWidth.plan(emptyList()))
    }
}
