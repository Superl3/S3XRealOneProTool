package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class DexDisplayOverridesTest {
    @Test fun parseAndRestoreExactPriorOverride() {
        val before=DexDisplayOverrides.parse("Physical size: 1920x1080\nOverride size: 1600x900\nPhysical density: 240\nOverride density: 200\n")!!
        val p=DexDisplayOverrides.Preset.SIZE_1200
        assertArrayEquals(arrayOf("/system/bin/wm","size","1920x1200","-d","22"),DexDisplayOverrides.command(22,p))
        assertArrayEquals(arrayOf("/system/bin/wm","size","1600x900","-d","22"),DexDisplayOverrides.command(22,p,before))
        assertArrayEquals(arrayOf("/system/bin/wm","density","200","-d","22"),DexDisplayOverrides.command(22,DexDisplayOverrides.Preset.DPI_172,before))
        assertFalse(DexDisplayOverrides.matches(p,before))
    }
    @Test fun noOverrideRestoresResetNotBaseNumber() {
        val before=DexDisplayOverrides.parse("Physical size: 1920x1080\nPhysical density: 240\n")!!
        assertArrayEquals(arrayOf("/system/bin/wm","density","reset","-d","22"),DexDisplayOverrides.command(22,DexDisplayOverrides.Preset.DPI_172,before))
        assertTrue(DexDisplayOverrides.matches(DexDisplayOverrides.Preset.RESET_SIZE,before))
        assertNull(DexDisplayOverrides.parse("Physical size: 1920x1080\n"))
        assertNull(DexDisplayOverrides.parse("Physical size: 1920x1080\nPhysical density: 240\nOverride density: unknown"))
        assertThrows(IllegalArgumentException::class.java) { DexDisplayOverrides.query(0) }
        assertThrows(IllegalArgumentException::class.java) { DexDisplayOverrides.command(0,DexDisplayOverrides.Preset.RESET_SIZE) }
    }
}
