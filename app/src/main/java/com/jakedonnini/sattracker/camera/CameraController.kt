package com.jakedonnini.sattracker.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.util.Size
import java.util.concurrent.Executors
import kotlin.math.atan

/**
 * Field of view of the back camera's full sensor, in the sensor's native landscape
 * orientation. In portrait, the screen's vertical FOV corresponds to [horizontalDeg].
 */
data class CameraFov(val horizontalDeg: Double, val verticalDeg: Double)

/**
 * Shows the back camera in a [PreviewView] via CameraX and reports the lens field of view,
 * which the overlay needs to project sky directions to pixels.
 *
 * Alongside the preview it binds a full-resolution 4:3 analysis stream shared by the zoom lens
 * in the camera hole ([magnifier]) and the sky-map scanner ([frameListener]); each does no work
 * unless it's in use.
 */
class CameraController(private val context: Context) {

    // Read straight from Camera2 so the globe's view pyramid is right before the camera is ever
    // opened; refined from the bound CameraX camera in start().
    private val _fov = MutableStateFlow(backCameraFov())
    val fov: StateFlow<CameraFov?> = _fov.asStateFlow()

    private var provider: ProcessCameraProvider? = null

    val magnifier = Magnifier()
    /** Also receives every analysis frame (on the analysis thread), before it's closed. */
    @Volatile var frameListener: ((ImageProxy) -> Unit)? = null

    /**
     * How long camera frames take to reach the app (capture → analysis), smoothed; null until
     * measured or when the camera's timestamps aren't on the elapsed-realtime clock. The preview
     * reaches the screen after about the same delay, so the overlay draws the attitude from
     * this long ago to stay in step with the image.
     */
    @Volatile var frameLatencyNanos: Long? = null
        private set
    @Volatile private var realtimeTimestamps = false
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null

    fun start(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get().also { this.provider = it }
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            // Same 4:3 full-sensor field of view as the preview, at as high a resolution as the
            // device streams, so the lens shows real detail rather than upscaled preview pixels.
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(4032, 3024), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(analysisExecutor) { image ->
                        image.use { frame ->
                            measureLatency(frame)
                            magnifier.process(frame)
                            frameListener?.invoke(frame)
                        }
                    }
                }
            try {
                provider.unbindAll()
                val camera = try {
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (e: IllegalArgumentException) {
                    // Device can't stream both: keep the preview, lose the zoom lens.
                    Log.w(TAG, "Preview + analysis not supported; zoom disabled", e)
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                }
                this.camera = camera
                realtimeTimestamps = timestampSourceIsRealtime(camera)
                frameLatencyNanos = null
                readFov(camera)?.let { _fov.value = it }
                Log.d(TAG, "Camera bound, FOV: ${_fov.value}, analysis: ${analysis.resolutionInfo?.resolution}")
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Releases the camera (e.g. while the globe screen is showing). */
    fun stop() {
        provider?.unbindAll()
        camera = null
    }

    /**
     * Maximum exposure compensation, so faint stars register during a night sky scan (design doc
     * §6.2b); off restores normal exposure.
     */
    fun setLowLightBoost(on: Boolean) {
        val cam = camera ?: return
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        cam.cameraControl.setExposureCompensationIndex(if (on) range.upper else 0)
    }

    private fun backCameraFov(): CameraFov? = try {
        val manager = context.getSystemService(CameraManager::class.java)
        manager.cameraIdList
            .map { manager.getCameraCharacteristics(it) }
            .firstOrNull { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?.let { fovFrom(it.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE), it.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()) }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read camera characteristics", e)
        null
    }

    private fun measureLatency(frame: ImageProxy) {
        if (!realtimeTimestamps) return
        val latency = SystemClock.elapsedRealtimeNanos() - frame.imageInfo.timestamp
        if (latency <= 0 || latency > MAX_PLAUSIBLE_LATENCY_NS) return
        val prev = frameLatencyNanos
        frameLatencyNanos = if (prev == null) latency else prev + (latency - prev) / LATENCY_SMOOTHING
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun timestampSourceIsRealtime(camera: Camera): Boolean =
        Camera2CameraInfo.from(camera.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    @OptIn(ExperimentalCamera2Interop::class)
    private fun readFov(camera: Camera): CameraFov? {
        val info = Camera2CameraInfo.from(camera.cameraInfo)
        val sensorSize = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focal = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()
        return fovFrom(sensorSize, focal)
    }

    private fun fovFrom(sensorSize: android.util.SizeF?, focal: Float?): CameraFov? {
        if (sensorSize == null || focal == null) return null
        fun fovDeg(size: Float) = Math.toDegrees(2 * atan(size / (2.0 * focal)))
        return CameraFov(fovDeg(sensorSize.width), fovDeg(sensorSize.height))
    }

    private companion object {
        const val TAG = "CameraController"
        const val MAX_PLAUSIBLE_LATENCY_NS = 500_000_000L
        const val LATENCY_SMOOTHING = 20
    }
}
