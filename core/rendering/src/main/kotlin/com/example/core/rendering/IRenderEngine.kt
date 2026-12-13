package com.example.core.rendering

import com.example.core.physics.QualityTier
import com.example.core.physics.RenderMetrics
import com.example.core.physics.RenderSnapshot

interface IRenderEngine {
    fun onSurfaceCreated()

    fun onSurfaceChanged(width: Int, height: Int)

    fun renderFrame(snapshot: RenderSnapshot, quality: QualityTier): RenderMetrics
}
