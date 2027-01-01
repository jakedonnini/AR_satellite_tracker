package com.jakedonnini.sattracker

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jakedonnini.sattracker.air.SkyAircraft
import com.jakedonnini.sattracker.data.remote.Airport
import com.jakedonnini.sattracker.ar.Projector
import com.jakedonnini.sattracker.camera.CameraController
import com.jakedonnini.sattracker.geometry.AzEl
import com.jakedonnini.sattracker.geometry.SkyMath
import com.jakedonnini.sattracker.orbit.NakedEye
import com.jakedonnini.sattracker.orbit.Visibility
import com.jakedonnini.sattracker.sensors.AttitudeTracker
import com.jakedonnini.sattracker.sensors.FieldQuality
import com.jakedonnini.sattracker.sensors.HeadingFusion
import com.jakedonnini.sattracker.sensors.HeadingStatus
import com.jakedonnini.sattracker.ui.AnalysisPanel
import com.jakedonnini.sattracker.ui.GlobeController
import com.jakedonnini.sattracker.ui.LoadingState
import com.jakedonnini.sattracker.ui.Screen
import com.jakedonnini.sattracker.skymap.SkyMapPhase
import com.jakedonnini.sattracker.skymap.SkyMapState
import com.jakedonnini.sattracker.skymap.SkyMapper
import com.jakedonnini.sattracker.ui.SkyDomeView
import com.jakedonnini.sattracker.ui.SkyOverlayView
import com.jakedonnini.sattracker.ui.SkyViewModel
import com.jakedonnini.sattracker.ui.TrackedSatellite
import com.jakedonnini.sattracker.ui.VerticalSlider
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val viewModel: SkyViewModel by viewModels()

    private lateinit var previewView: PreviewView
    private lateinit var overlay: SkyOverlayView
    private lateinit var hud: TextView
    private lateinit var infoCard: TextView
    private lateinit var clearButton: Button
    private lateinit var analyzeButton: Button
    private lateinit var headingButton: Button
    private lateinit var headingPanel: View
    private lateinit var headingText: TextView
    private lateinit var headingCompass: Button
    private lateinit var headingScan: Button
    private lateinit var scanPanel: View
    private lateinit var scanText: TextView
    private lateinit var scanDone: Button
    private lateinit var skyDome: SkyDomeView
    private var headingPanelOpen = false
    /** True while a sky scan is on screen. */
    private var scanning = false
    private var scanLoop: Job? = null
    private lateinit var zoomSlider: VerticalSlider
    private lateinit var analysisPanel: AnalysisPanel
    private lateinit var cameraController: CameraController
    private var hudExpanded = true

    private lateinit var arLayer: View
    private lateinit var globeLayer: View
    private lateinit var globe: GlobeController
    private lateinit var globeTitle: TextView
    private lateinit var loadingPanel: View
    private lateinit var loadingLabel: TextView
    private lateinit var loadingBar: ProgressBar
    private lateinit var openArButton: Button
    private lateinit var centerOnMeButton: Button
    private lateinit var layersButton: Button
    private lateinit var layersPanel: View

    private val closeAnalysis = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.closeAnalysis()
    }

    /** On the AR screen, Back returns to the globe instead of leaving the app. */
    private val backToGlobe = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.showScreen(Screen.GLOBE)
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsResult() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        overlay = findViewById(R.id.skyOverlay)
        hud = findViewById(R.id.debugHud)
        infoCard = findViewById(R.id.infoCard)
        clearButton = findViewById(R.id.clearSelection)
        analyzeButton = findViewById(R.id.analyzeButton)
        analysisPanel = AnalysisPanel(findViewById(android.R.id.content)) { viewModel.closeAnalysis() }
        analyzeButton.setOnClickListener {
            viewModel.focus.value?.satellite?.let(viewModel::analyze)
        }
        cameraController = CameraController(this)
        arLayer = findViewById(R.id.arLayer)
        globeLayer = findViewById(R.id.globeLayer)
        globeTitle = findViewById(R.id.globeTitle)
        loadingPanel = findViewById(R.id.loadingPanel)
        loadingLabel = findViewById(R.id.loadingLabel)
        loadingBar = findViewById(R.id.loadingBar)
        openArButton = findViewById(R.id.openAr)
        centerOnMeButton = findViewById(R.id.centerOnMe)

        globe = GlobeController(
            findViewById<WebView>(R.id.globeWebView),
            catalogJson = { viewModel.globeCatalogJson },
            positions = { viewModel.globePositions },
        ).also { it.start() }
        openArButton.setOnClickListener { viewModel.showScreen(Screen.AR) }
        findViewById<Button>(R.id.openGlobe).setOnClickListener { viewModel.showScreen(Screen.GLOBE) }
        centerOnMeButton.setOnClickListener { globe.flyToUser() }
        layersButton = findViewById(R.id.layersButton)
        layersPanel = findViewById(R.id.layersPanel)
        layersButton.setOnClickListener {
            layersPanel.isVisible = !layersPanel.isVisible
        }
        val layerBoxes = listOf(R.id.layerVisibility, R.id.layerFov, R.id.layerHorizon, R.id.layerInView, R.id.layerOutOfView)
            .map { findViewById<CheckBox>(it) }
        val pushLayers = {
            globe.setLayers(
                GlobeController.Layers(
                    visibility = layerBoxes[0].isChecked,
                    fov = layerBoxes[1].isChecked,
                    horizon = layerBoxes[2].isChecked,
                    inView = layerBoxes[3].isChecked,
                    outOfView = layerBoxes[4].isChecked,
                )
            )
        }
        layerBoxes.forEach { box -> box.setOnCheckedChangeListener { _, _ -> pushLayers() } }
        onBackPressedDispatcher.addCallback(this, backToGlobe)
        // Registered last so it runs first: Back closes the Analyze panel before anything else.
        onBackPressedDispatcher.addCallback(this, closeAnalysis)

        overlay.frameSource = {
            // The attitude when the preview frame now on screen was captured, so the overlay
            // moves with the camera image rather than ahead of it.
            val latency = cameraController.frameLatencyNanos
            val tracker = viewModel.attitudeTracker
            val synced = if (latency != null) tracker.attitudeAt(SystemClock.elapsedRealtimeNanos() - latency) else tracker.attitude.value
            synced?.let { attitude ->
                SkyOverlayView.Frame(
                    attitude = attitude,
                    snapshot = viewModel.snapshot.value,
                    fov = cameraController.fov.value,
                    focus = viewModel.focus.value,
                    locked = viewModel.locked.value,
                    air = viewModel.air.value,
                )
            }
        }
        overlay.onFocusChanged = viewModel::setFocus
        overlay.onAircraftFocusChanged = viewModel::setAircraftFocus
        overlay.magnifier = cameraController.magnifier
        zoomSlider = findViewById(R.id.zoomSlider)
        zoomSlider.topLabel = "%.0fx".format(MAX_ZOOM)
        zoomSlider.bottomLabel = "1x"
        zoomSlider.onValueChanged = { setZoom(it) }
        overlay.onHoleChanged = { open ->
            // Fresh at 1x each time the hole opens, so the view never starts out zoomed.
            setZoom(0f)
            zoomSlider.visibility = if (open) View.VISIBLE else View.GONE
        }
        overlay.onSatelliteTapped = viewModel::toggleLock
        clearButton.setOnClickListener { viewModel.clearLocks() }
        headingButton = findViewById(R.id.headingButton)
        headingPanel = findViewById(R.id.headingPanel)
        headingText = findViewById(R.id.headingText)
        headingCompass = findViewById(R.id.headingCompass)
        headingScan = findViewById(R.id.headingScan)
        scanPanel = findViewById(R.id.scanPanel)
        scanText = findViewById(R.id.scanText)
        scanDone = findViewById(R.id.scanDone)
        skyDome = findViewById(R.id.skyDome)
        headingButton.setOnClickListener { if (!scanning) setHeadingPanelOpen(!headingPanelOpen) }
        headingCompass.setOnClickListener {
            viewModel.useCompass()
            setHeadingPanelOpen(false)
        }
        headingScan.setOnClickListener { startScan() }
        findViewById<Button>(R.id.scanCancel).setOnClickListener { endScan(finished = false) }
        scanDone.setOnClickListener { if (viewModel.finishSkyScan()) endScan(finished = true) }
        cameraController.frameListener = viewModel.skyMapper::onFrame
        hud.setOnClickListener { hudExpanded = !hudExpanded }
        // Debug: long-press the HUD to A/B the raw compass-driven attitude against the fused one.
        hud.setOnLongClickListener {
            val tracker = viewModel.attitudeTracker
            tracker.mode = if (tracker.mode == AttitudeTracker.Mode.FUSED) AttitudeTracker.Mode.RAW else AttitudeTracker.Mode.FUSED
            Log.i(TAG, "Attitude mode → ${tracker.mode}")
            true
        }

        // Field diagnostics for heading drift (design doc §6.2); overwritten each launch.
        viewModel.attitudeTracker.recordDiagnostics(java.io.File(filesDir, "heading_log.csv"))

        observeState()

        if (hasPermission(Manifest.permission.CAMERA) && hasLocationPermission()) {
            onPermissionsResult()
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setActive(true)
        startLocationIfPermitted()
    }

    override fun onStop() {
        super.onStop()
        viewModel.setActive(false)
        viewModel.locationTracker.stop()
    }

    private fun onPermissionsResult() {
        if (!hasPermission(Manifest.permission.CAMERA)) Log.w(TAG, "Camera permission denied")
        if (viewModel.screen.value == Screen.AR) startCameraIfPermitted()
        startLocationIfPermitted()
    }

    /** Slider position 0..1 → zoom 1x..MAX_ZOOM, exponential so each step feels the same. */
    private fun setZoom(position: Float) {
        zoomSlider.value = position
        val zoom = Math.pow(MAX_ZOOM, position.toDouble()).toFloat()
        overlay.zoom = zoom
        zoomSlider.valueLabel = if (position > 0.01f) "%.1fx".format(zoom) else ""
    }

    private fun startCameraIfPermitted() {
        if (hasPermission(Manifest.permission.CAMERA)) cameraController.start(this, previewView)
    }

    /** Shows one screen; the other is hidden and its expensive work (camera, WebGL) paused. */
    private fun applyScreen(screen: Screen) {
        when (screen) {
            Screen.AR -> {
                globeLayer.visibility = View.GONE
                globe.onHidden()
                arLayer.visibility = View.VISIBLE
                startCameraIfPermitted()
                overlay.invalidate() // restart the overlay's per-frame redraw loop
            }
            Screen.GLOBE -> {
                if (scanning) endScan(finished = false)
                setHeadingPanelOpen(false)
                arLayer.visibility = View.GONE
                cameraController.stop()
                viewModel.setFocus(null)
                globeLayer.visibility = View.VISIBLE
                globe.onShown()
            }
        }
        backToGlobe.isEnabled = screen == Screen.AR
    }

    private fun renderLoading(state: LoadingState) {
        loadingBar.progress = (state.progress * loadingBar.max).toInt()
        loadingLabel.text = state.error ?: state.stage
        val ready = state.done && state.error == null
        loadingPanel.visibility = if (ready) View.GONE else View.VISIBLE
        openArButton.visibility = if (state.done) View.VISIBLE else View.GONE
        centerOnMeButton.visibility = if (ready) View.VISIBLE else View.GONE
        layersButton.visibility = if (ready) View.VISIBLE else View.GONE
        // The page may have loaded after the user changed layers; make sure it has them.
        if (ready) globe.resendLayers()
        globeTitle.visibility = if (ready) View.VISIBLE else View.GONE
        viewModel.skyModel.value?.let { sky ->
            // Title plus a colour legend for the likely-visible tiers (design doc §12.3).
            globeTitle.text = SpannableStringBuilder().apply {
                append(getString(R.string.globe_title, sky.size))
                append("\n")
                inSpans(ForegroundColorSpan(SkyOverlayView.VISIBLE_COLOR)) { append("● ") }
                inSpans(RelativeSizeSpan(0.9f)) { append(getString(R.string.legend_visible)) }
                append("\n")
                inSpans(ForegroundColorSpan(SkyOverlayView.VISIBLE_IN_VIEW_COLOR)) { append("● ") }
                inSpans(RelativeSizeSpan(0.9f)) { append(getString(R.string.legend_visible_in_view)) }
            }
        }
    }

    /** Sends the user's position and live camera view to the globe (~10 Hz while it's showing). */
    private fun pushGlobePose() {
        val loc = viewModel.locationTracker.location.value ?: return
        val att = viewModel.attitudeTracker.attitude.value ?: return
        val w = globeLayer.width.toFloat()
        val h = globeLayer.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val fov = cameraController.fov.value?.horizontalDeg ?: DEFAULT_LONG_FOV_DEG
        val dirs = Projector.viewDirections(att.rotationMatrix, att.declinationDeg, w, h, fov)
        globe.pushPose(loc.latitude, loc.longitude, loc.altitude, dirs)
    }

    private fun pushGlobeLocked(locked: List<TrackedSatellite>, orbits: Map<Int, FloatArray>) {
        globe.pushLocked(locked.map {
            val color = SkyOverlayView.LOCK_COLORS[(it.colorSlot ?: 0) % SkyOverlayView.LOCK_COLORS.size]
            GlobeController.LockedSatellite(
                id = it.satellite.noradId,
                name = it.satellite.name,
                color = String.format("#%06X", color and 0xFFFFFF),
                path = orbits[it.satellite.noradId],
            )
        })
    }

    @SuppressLint("MissingPermission") // checked by hasLocationPermission()
    private fun startLocationIfPermitted() {
        if (hasLocationPermission()) viewModel.locationTracker.start(mainLooper)
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(viewModel.focus, viewModel.locked, viewModel.focusedAircraft) { focus, locked, aircraft ->
                        Triple(focus, locked, aircraft)
                    }.collect { (focus, locked, aircraft) -> renderSelection(focus, locked, aircraft) }
                }
                launch { viewModel.screen.collect(::applyScreen) }
                launch {
                    combine(viewModel.analysis, viewModel.locked) { state, locked -> state to locked }
                        .collect { (state, locked) ->
                            analysisPanel.render(state, locked.firstOrNull { it.satellite.noradId == state?.satellite?.noradId })
                            closeAnalysis.isEnabled = state != null
                        }
                }
                launch { viewModel.loading.collect(::renderLoading) }
                launch { cameraController.fov.collect { viewModel.cameraFovDeg = it?.horizontalDeg } }
                launch { viewModel.skyMapper.state.collect(::renderReferences) }
                launch {
                    combine(viewModel.locked, viewModel.lockedOrbits) { locked, orbits -> locked to orbits }
                        .collect { (locked, orbits) -> pushGlobeLocked(locked, orbits) }
                }
                launch {
                    while (true) {
                        if (viewModel.screen.value == Screen.GLOBE) pushGlobePose()
                        delay(GLOBE_POSE_MS)
                    }
                }
                launch {
                    var ticks = 0
                    while (true) {
                        hud.text = buildHud()
                        renderHeadingButton()
                        if (headingPanelOpen) renderHeadingPanel()
                        if (++ticks % 10 == 0) {
                            viewModel.attitudeTracker.attitude.value?.let {
                                Log.d(TAG, "jitter ${it.mode} ${it.jitterDeg} az ${it.boresight.azimuthDeg} el ${it.boresight.elevationDeg}")
                            }
                        }
                        delay(HUD_REFRESH_MS)
                    }
                }
            }
        }
    }

    /**
     * The info card shows the focused satellite, or the most recently locked one when nothing
     * is under the reticle. The clear button shows whenever anything is locked.
     */
    private fun renderSelection(focus: TrackedSatellite?, locked: List<TrackedSatellite>, aircraft: SkyAircraft?) {
        clearButton.visibility = if (locked.isEmpty()) View.GONE else View.VISIBLE
        if (scanning) {
            // The scan panel takes the bottom of the screen; satellites are hidden meanwhile.
            analyzeButton.visibility = View.GONE
            infoCard.visibility = View.GONE
            return
        }
        // Analyze is offered for a locked satellite that's in the reticle.
        val focusLocked = focus != null && locked.any { it.satellite.noradId == focus.satellite.noradId }
        analyzeButton.visibility = if (focusLocked) View.VISIBLE else View.GONE
        if (focusLocked) analyzeButton.text = getString(R.string.analyze_named, focus!!.satellite.name)
        clearButton.text = getString(R.string.clear_selection, locked.size)

        // An aircraft in the reticle wins over anything but a locked satellite there: it's the
        // likelier explanation for a moving light, and that's the question being asked.
        if (aircraft != null && !focusLocked) {
            renderAircraftCard(aircraft, alsoInCircle = focus?.satellite?.name)
            return
        }

        // Prefer the locked copy of the focused satellite: it carries the color slot.
        val shown = focus?.let { f -> locked.firstOrNull { it.satellite.noradId == f.satellite.noradId } ?: f }
            ?: locked.lastOrNull()
        if (shown == null) {
            infoCard.visibility = View.GONE
            return
        }
        val sat = shown.satellite
        val d = shown.details
        val color = shown.colorSlot?.let { SkyOverlayView.LOCK_COLORS[it % SkyOverlayView.LOCK_COLORS.size] }
        infoCard.text = SpannableStringBuilder().apply {
            if (color != null) inSpans(ForegroundColorSpan(color), RelativeSizeSpan(1.3f)) { append("● ") }
            inSpans(StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.3f)) { append(sat.name) }
            append("\n")
            inSpans(ForegroundColorSpan(0xFFB0B0B0.toInt())) {
                append("NORAD ${sat.noradId}")
                if (sat.objectId.isNotBlank()) append("  ·  ${sat.objectId}")
            }
            if (d != null) {
                append("\n\n")
                append("Altitude  %,.0f km     Range  %,.0f km\n".format(d.altitudeKm, d.rangeKm))
                append("Speed     %.2f km/s   %s\n".format(d.speedKmS, if (d.rising) "↑ rising" else "↓ setting"))
                append("Az %.1f°   El %.1f°\n".format(d.azimuthDeg, d.elevationDeg))
                val v = d.visibility
                val (text, tint) = when (v.status) {
                    NakedEye.LIKELY_VISIBLE -> "Likely visible · mag %.1f".format(v.magnitude) to SkyOverlayView.VISIBLE_COLOR
                    NakedEye.TOO_FAINT -> "Too faint to see · mag %.1f".format(v.magnitude) to 0xFFB0B0B0.toInt()
                    NakedEye.IN_SHADOW -> "In Earth's shadow" to 0xFFB0B0B0.toInt()
                    NakedEye.SKY_TOO_BRIGHT -> "Sky too bright (Sun %+.0f°)".format(v.observerSunElevationDeg) to 0xFFB0B0B0.toInt()
                    NakedEye.TOO_LOW -> "Too low to see (below 10°)" to 0xFFB0B0B0.toInt()
                }
                inSpans(ForegroundColorSpan(tint), StyleSpan(Typeface.BOLD)) { append(text) }
            }
            append("\n")
            inSpans(ForegroundColorSpan(0xFF909090.toInt()), RelativeSizeSpan(0.85f)) {
                append(if (color != null) "Locked · tap it to release" else "Tap to lock and track")
            }
        }
        infoCard.visibility = View.VISIBLE
    }

    // ---- Heading source: compass or sky map (design doc §6.2b) ----

    private fun setHeadingPanelOpen(open: Boolean) {
        headingPanelOpen = open
        headingPanel.visibility = if (open) View.VISIBLE else View.GONE
        if (open) renderHeadingPanel()
    }

    private fun skyMapActive() = viewModel.skyMapper.state.value.phase == SkyMapPhase.ACTIVE ||
        viewModel.attitudeTracker.attitude.value?.heading?.alignedTo != null

    private fun renderHeadingButton() {
        val heading = viewModel.attitudeTracker.attitude.value?.heading
        headingButton.text = getString(
            when {
                scanning -> R.string.heading_scanning
                skyMapActive() -> R.string.heading_sky_map
                heading?.field == FieldQuality.DISTURBED -> R.string.heading_compass_off
                else -> R.string.heading_compass
            }
        )
    }

    private fun renderHeadingPanel() {
        val heading = viewModel.attitudeTracker.attitude.value?.heading
        val state = viewModel.skyMapper.state.value
        val sky = skyMapActive()
        headingText.text = buildString {
            when {
                sky -> {
                    append("Now: sky map")
                    if (state.phase == SkyMapPhase.ACTIVE) {
                        val names = state.references.map { it.name }
                        if (names.isNotEmpty()) append(", tracking ${names.joinToString(", ")}")
                        val age = (System.currentTimeMillis() - state.lastFixMillis) / 1000
                        append(if (state.lastFixMillis > 0) ", last fix ${age}s ago" else "")
                    } else {
                        append(", not tracking (rescan to resume)")
                    }
                    if (heading?.alignmentApproximate == true) append(". Rescan for full accuracy")
                }
                heading?.field == FieldQuality.DISTURBED -> append("Now: compass, disturbed nearby (heading held by the gyro)")
                else -> append("Now: compass")
            }
            append("\n\nCompass: quick, but metal, cars and buildings throw it off.")
            append("\nSky map: scan the whole sky once. The Sun, Moon, planets or bright stars then fix north, and keep correcting it while they're in view.")
        }
        headingCompass.isEnabled = sky
        headingCompass.alpha = if (sky) 1f else DISABLED_ALPHA
        headingScan.setText(if (sky) R.string.rescan_sky else R.string.scan_sky)
    }

    /** Opens the scan: fog over the sky, the progress dome and guidance; the camera boosts exposure at night. */
    private fun startScan() {
        setHeadingPanelOpen(false)
        scanning = true
        viewModel.startSkyScan()
        viewModel.skyMapper.viewTanHalf = viewTanHalf()
        overlay.scanCoverage = viewModel.skyMapper.coverage
        scanPanel.visibility = View.VISIBLE
        val night = (viewModel.snapshot.value?.sunElevationDeg ?: 0.0) < NIGHT_SUN_ELEVATION_DEG
        if (night) cameraController.setLowLightBoost(true)
        renderSelection(viewModel.focus.value, viewModel.locked.value, viewModel.focusedAircraft.value)
        scanLoop?.cancel()
        scanLoop = lifecycleScope.launch {
            while (scanning) {
                renderScan()
                delay(SCAN_FRAME_MS)
            }
        }
    }

    private fun endScan(finished: Boolean) {
        if (!finished) viewModel.cancelSkyScan()
        scanning = false
        scanLoop?.cancel()
        overlay.scanCoverage = null
        overlay.scanMarks = emptyList()
        scanPanel.visibility = View.GONE
        cameraController.setLowLightBoost(false)
        renderSelection(viewModel.focus.value, viewModel.locked.value, viewModel.focusedAircraft.value)
        renderReferences(viewModel.skyMapper.state.value)
    }

    private fun renderScan() {
        val state = viewModel.skyMapper.state.value
        overlay.scanMarks = state.landmarks
        viewModel.attitudeTracker.attitude.value?.gameRotation?.let { g ->
            // Gyro-frame direction of the camera, to turn the dome with the user.
            val look = SkyMath.toAzEl(SkyMath.cameraBoresight(g))
            skyDome.update(viewModel.skyMapper.coverage, state.landmarks, look.azimuthDeg, look.elevationDeg, state.ready)
        }
        scanText.text = buildString {
            append(
                when {
                    state.tooFast -> "Slow down a little: the stars smear when the phone moves fast."
                    state.coveredFraction < SkyMapper.REQUIRED_COVERAGE -> "Sweep slowly across the sky to clear the fog."
                    state.solution == null && state.daytime -> "Sky covered. Point at the Sun or Moon so it can be found."
                    state.solution == null -> "Sky covered. Still looking for the Moon, a planet or 3 bright stars."
                    else -> "Sky map ready. Tap Done."
                }
            )
            append("\n")
            val s = state.solution
            when {
                s != null -> append("Found ${s.names.joinToString(", ")}  ·  ±%.1f°".format(s.rmsDeg))
                state.daytime -> append("Daytime: uses the Sun or Moon. Don't look at the Sun directly.")
                else -> append("Night: uses the Moon, planets and bright stars.")
            }
        }
        scanDone.isEnabled = state.ready
        scanDone.alpha = if (state.ready) 1f else DISABLED_ALPHA
    }

    /** Sky-map heading in use: mark the reference objects where they are now (true frame). */
    private fun renderReferences(state: SkyMapState) {
        overlay.references = state.references.map { t ->
            val dir = SkyMath.toEnu(AzEl(t.azDeg, t.elDeg))
            SkyOverlayView.Reference(dir.e, dir.n, dir.u, t.name)
        }
    }

    /** The screen's half-extent as tangents of the camera view, for scan coverage. */
    private fun viewTanHalf(): DoubleArray? {
        val w = overlay.width.toFloat()
        val h = overlay.height.toFloat()
        if (w <= 0f || h <= 0f) return null
        val f = Projector.focalLengthPx(w, h, cameraController.fov.value?.horizontalDeg ?: DEFAULT_LONG_FOV_DEG)
        return doubleArrayOf(w / 2.0 / f, h / 2.0 / f)
    }

    private fun headingLine(h: HeadingStatus): String {
        val field = when (h.field) {
            FieldQuality.CLEAN -> "clean"
            FieldQuality.DISTURBED -> "DISTURBED"
            FieldQuality.UNKNOWN -> "unchecked"
        }
        val dev = if (h.fieldStrengthDeviationPct.isNaN()) "" else
            " (%+.0f%%, dip %+.1f°)".format(h.fieldStrengthDeviationPct, h.dipDeviationDeg)
        val source = when {
            h.alignedTo != null -> {
                val mins = h.alignedAtMillis?.let { (System.currentTimeMillis() - it) / 60_000 } ?: 0
                "${h.alignedTo}, set ${mins}m ago" + if (h.alignmentApproximate) ", rescan" else ""
            }
            h.state == HeadingFusion.State.HELD -> "gyro hold (compass ignored)"
            else -> "compass"
        }
        return "HEADING $source\n        field $field$dev"
    }

    private fun renderAircraftCard(a: SkyAircraft, alsoInCircle: String?) {
        val ac = a.aircraft
        infoCard.text = SpannableStringBuilder().apply {
            inSpans(ForegroundColorSpan(SkyOverlayView.AIRCRAFT_COLOR), RelativeSizeSpan(1.3f)) { append("● ") }
            inSpans(StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.3f)) { append(ac.callsign) }
            append("\n")
            inSpans(ForegroundColorSpan(SkyOverlayView.AIRCRAFT_COLOR), StyleSpan(Typeface.BOLD)) {
                append("Aircraft, not a satellite")
            }
            append("\n")
            // Who and what: airline from the callsign prefix, airframe from the registry.
            val d = a.details
            val who = listOfNotNull(
                a.airline?.name ?: d?.owner,
                listOfNotNull(d?.manufacturer, d?.type).joinToString(" ").takeIf { it.isNotBlank() },
                d?.registration,
            )
            if (who.isNotEmpty()) append(who.joinToString("  ·  ")).append("\n")
            inSpans(ForegroundColorSpan(0xFFB0B0B0.toInt())) {
                append("ICAO ${ac.icao24.uppercase()}")
                if (ac.originCountry.isNotBlank()) append("  ·  ${ac.originCountry}")
            }
            append("\n\n")
            val route = a.route
            when {
                route != null -> {
                    append("From      ${airport(route.origin)}\n")
                    append("To        ${airport(route.destination)}\n")
                }
                a.routeRejected -> inSpans(ForegroundColorSpan(0xFFB0B0B0.toInt())) {
                    append("Route unknown (the listed route doesn't match where it's flying)\n")
                }
            }
            append("Altitude  %,.0f ft (%.1f km)%s\n".format(ac.altitudeM * FEET_PER_METER, ac.altitudeM / 1000, if (ac.altitudeIsGeometric) "" else " baro"))
            append("Speed     %,.0f kt     Heading %03.0f°\n".format(ac.speedMs * KNOTS_PER_MS, ac.trackDeg))
            append("Range     %.1f km    El %.1f°\n".format(a.rangeKm, a.elevationDeg))
            val climb = ac.verticalRateMs * FEET_PER_METER * 60
            if (Math.abs(climb) >= 100) append(if (climb > 0) "Climbing %,.0f ft/min\n".format(climb) else "Descending %,.0f ft/min\n".format(-climb))
            if (alsoInCircle != null) {
                inSpans(ForegroundColorSpan(0xFFB0B0B0.toInt())) { append("Satellite $alsoInCircle is also in the circle\n") }
            }
            inSpans(ForegroundColorSpan(0xFF909090.toInt()), RelativeSizeSpan(0.85f)) {
                append("Position %d s old · ADS-B: OpenSky Network · route, aircraft: adsbdb".format(
                    (System.currentTimeMillis() / 1000 - ac.positionTimeSec).coerceAtLeast(0)))
            }
        }
        infoCard.visibility = View.VISIBLE
    }

    private fun airport(a: Airport): String = buildString {
        append(a.municipality?.takeIf { it.isNotBlank() } ?: a.name)
        if (a.code.isNotBlank()) append(" (${a.code})")
        a.country?.takeIf { it.isNotBlank() }?.let { append(", $it") }
    }

    private fun buildHud(): String = buildString {
        val loc = viewModel.locationTracker.location.value
        val att = viewModel.attitudeTracker.attitude.value
        val sky = viewModel.skyModel.value
        val snapshot = viewModel.snapshot.value

        if (!hudExpanded) {
            append("ⓘ ")
            append(if (sky == null) "loading…" else "${snapshot?.objects?.count { it.position.u > 0 } ?: 0} sats up")
            return@buildString
        }

        appendLine(
            if (loc == null) "GPS     waiting for fix…"
            else "GPS     ±%.0f m  alt %.0f m".format(loc.accuracy, loc.altitude)
        )
        when {
            !viewModel.attitudeTracker.isSupported -> appendLine("POINT   no rotation-vector sensor")
            att == null -> appendLine("POINT   waiting for sensors…")
            else -> appendLine(
                "POINT   az %.1f°  el %.1f°  decl %+.1f°\n        heading ±%s  mag %s\n        %s  jitter %s".format(
                    att.boresight.azimuthDeg, att.boresight.elevationDeg, att.declinationDeg,
                    att.headingAccuracyDeg?.let { "%.0f°".format(it) } ?: "?",
                    accuracyLabel(att.magnetometerAccuracy),
                    att.mode,
                    att.jitterDeg?.let { "%.3f°".format(it) } ?: "…",
                )
            ).also { appendLine(headingLine(att.heading)) }
        }
        snapshot?.let {
            appendLine("SUN     el %+.1f°  %s".format(it.sunElevationDeg, Visibility.skyCondition(it.sunElevationDeg).label))
        }
        val fov = cameraController.fov.value
        appendLine(
            if (fov == null) "CAMERA  no FOV yet"
            else "CAMERA  FOV %.1f° × %.1f°".format(fov.horizontalDeg, fov.verticalDeg)
        )
        append(
            if (sky == null) "CATALOG loading…"
            else "CATALOG ${sky.size} LEO  |  ${snapshot?.objects?.count { it.position.u > 0 } ?: 0} above horizon"
        )
        val air = viewModel.air.value
        val problem = viewModel.airProblem
        append("\nAIR     ")
        append(
            when {
                air != null -> "%d aircraft within %.0f km  (%d s ago%s)".format(
                    air.aircraft.size, SkyViewModel.AIR_RADIUS_KM,
                    (System.currentTimeMillis() - air.fetchedAtMillis) / 1000,
                    air.creditsRemaining?.let { ", $it credits left" } ?: "",
                ) + (problem?.let { ", $it" } ?: "")
                problem != null -> problem
                else -> "waiting…"
            }
        )
    }

    private fun accuracyLabel(status: Int) = when (status) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "high"
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "medium"
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "LOW – calibrate"
        else -> "UNRELIABLE – calibrate"
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasLocationPermission() =
        hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)

    private companion object {
        const val TAG = "MainActivity"
        const val HUD_REFRESH_MS = 200L
        const val GLOBE_POSE_MS = 100L
        const val MAX_ZOOM = 8.0
        const val FEET_PER_METER = 3.28084
        const val KNOTS_PER_MS = 1.943844
        const val DISABLED_ALPHA = 0.4f
        /** Scan screen refresh (dome rotation, guidance text). */
        const val SCAN_FRAME_MS = 33L
        /** Darker than this, the scan boosts camera exposure so faint stars register. */
        const val NIGHT_SUN_ELEVATION_DEG = -6.0
        /** Used until the camera's real FOV is known. */
        const val DEFAULT_LONG_FOV_DEG = 70.0
    }
}
