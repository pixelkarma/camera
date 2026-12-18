package com.pixelkarma.camera

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.view.TextureView
import androidx.annotation.RequiresApi

@RequiresApi(33)
internal class GpuViewfinder {
    private var shader: RuntimeShader? = null
    private var lastView: TextureView? = null
    private var lastEffects: ViewfinderEffects? = null

    fun update(view: TextureView, effects: ViewfinderEffects) {
        if (lastView === view && lastEffects == effects) return
        view.setRenderEffect(if (effects.enabled) effect(view, effects) else null)
        lastView = view
        lastEffects = effects
    }

    private fun effect(view: TextureView, effects: ViewfinderEffects): RenderEffect {
        val program = shader ?: view.resources.assets.open("viewfinder.agsl").bufferedReader().use {
            RuntimeShader(it.readText())
        }.also { shader = it }
        val filter = effects.filter
        val density = view.resources.displayMetrics.density
        program.setIntUniform("peaking", if (effects.peaking) 1 else 0)
        program.setFloatUniform("zebraThreshold", zebraLumaThreshold(effects.zebraPercent).toFloat())
        program.setFloatUniform("edgeStep", 1.5f * density)
        program.setFloatUniform("stripeWidth", 5f * density)
        program.setIntUniform("grade", if (filter != PhotoFilter.ORIGINAL) 1 else 0)
        program.setFloatUniform("saturation", filter.saturation.toFloat())
        program.setFloatUniform("contrast", filter.contrast)
        program.setFloatUniform("lift", filter.lift.toFloat())
        program.setFloatUniform("tint", filter.redShift.toFloat(), filter.greenShift.toFloat(), filter.blueShift.toFloat())
        return RenderEffect.createRuntimeShaderEffect(program, "preview")
    }
}
