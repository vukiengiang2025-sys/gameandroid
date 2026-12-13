package com.example.core.rendering

enum class ColorPalette(val shaderIndex: Int) {
    NEON_CYAN_MAGENTA(0),
    SOLAR_FIRE(1),
    PASTEL(2),
    VELOCITY_HEATMAP(3);

    fun next(): ColorPalette {
        val entries = entries
        return entries[(ordinal + 1) % entries.size]
    }
}
