package com.example.core.rendering

import org.junit.Assert.assertEquals
import org.junit.Test

class ColorPaletteTest {

    @Test
    fun `next cycles deterministically through all four palettes`() {
        var palette = ColorPalette.NEON_CYAN_MAGENTA
        assertEquals(0, palette.shaderIndex)
        palette = palette.next()
        assertEquals(ColorPalette.SOLAR_FIRE, palette)
        palette = palette.next()
        assertEquals(ColorPalette.PASTEL, palette)
        palette = palette.next()
        assertEquals(ColorPalette.VELOCITY_HEATMAP, palette)
        palette = palette.next()
        assertEquals(ColorPalette.NEON_CYAN_MAGENTA, palette)
    }
}
