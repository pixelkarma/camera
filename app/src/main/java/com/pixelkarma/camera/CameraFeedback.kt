package com.pixelkarma.camera

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView

internal fun View.cameraTick() {
    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

@Composable
internal fun withCameraTick(action: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        view.cameraTick()
        action()
    }
}
