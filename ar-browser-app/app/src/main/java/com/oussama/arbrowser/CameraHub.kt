package com.oussama.arbrowser

import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

/**
 * The back camera, shared by the "real room" view and hand tracking: whichever of the two is
 * switched on is bound, so both can run at once from one camera.
 */
class CameraHub(private val act: ComponentActivity, private val onError: (String) -> Unit) {
    private var provider: ProcessCameraProvider? = null
    private var asked = false
    private var preview: Preview? = null
    private var rotation = 0

    var analysis: ImageAnalysis? = null
        set(v) { field = v; v?.targetRotation = rotation; rebind() }

    var previewView: PreviewView? = null
        set(v) { field = v; rebind() }

    /** Screen turned (e.g. glasses mode is landscape): camera pictures follow. */
    fun setRotation(r: Int) {
        rotation = r
        analysis?.targetRotation = r
        preview?.targetRotation = r
    }

    private fun rebind() {
        val p = provider
        if (p == null) {
            if (asked) return
            asked = true
            val future = ProcessCameraProvider.getInstance(act)
            future.addListener({
                try { provider = future.get(); rebind() } catch (e: Exception) { onError(e.message ?: "camera error") }
            }, ContextCompat.getMainExecutor(act))
            return
        }
        try {
            p.unbindAll()
            val cases = mutableListOf<UseCase>()
            preview = previewView?.let { pv ->
                Preview.Builder().setTargetRotation(rotation).build().also { it.setSurfaceProvider(pv.surfaceProvider); cases.add(it) }
            }
            analysis?.let { cases.add(it) }
            if (cases.isNotEmpty()) p.bindToLifecycle(act, CameraSelector.DEFAULT_BACK_CAMERA, *cases.toTypedArray())
        } catch (e: Exception) {
            onError(e.message ?: "camera error")
        }
    }
}
