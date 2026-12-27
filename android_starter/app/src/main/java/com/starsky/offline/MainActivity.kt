package com.starsky.offline

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tan

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var starOverlay: StarOverlayView
    private lateinit var sensorHelper: PhoneSensorHelper
    private lateinit var catalog: StarCatalog
    private lateinit var constellations: List<Constellation>
    private lateinit var deepSkyObjects: List<DeepSkyObject>

    private var camera: Camera? = null
    private var baseHfovDeg = 65.0
    private var zoomRatio = 1.0f
    private var maxZoomRatio = 6.0f

    private var displayFilter = DisplayFilter()
    private var targetStarIndex: Int? = null
    private var targetConstellation: Constellation? = null
    private var targetSolarBodyId: String? = null
    private var targetDeepSky: DeepSkyObject? = null
    private var lastPose: PhoneSkyPose? = null

    private var isoMin = 100
    private var isoMax = 3200
    private var shutterMinNs = 1_000_000L      // 1/1000s
    private var shutterMaxNs = 500_000_000L    // 1/2s

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.CAMERA] == true) startCamera()
        startSensors()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        starOverlay = findViewById(R.id.starOverlay)

        try {
            catalog = StarCatalog.loadFromAssets(assets)
            constellations = StarCatalog.loadConstellations(assets)
            deepSkyObjects = StarCatalog.loadDeepSkyObjects(assets)
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Lỗi nạp dữ liệu sao")
                .setMessage(e.message ?: e.toString())
                .setPositiveButton("Đóng") { _, _ -> finish() }
                .show()
            return
        }

        sensorHelper = PhoneSensorHelper(this) { pose ->
            lastPose = pose
            renderOverlay(pose)
        }
        baseHfovDeg = sensorHelper.getRearCameraHorizontalFovDeg()

        starOverlay.onPinchZoomListener = { scaleFactor ->
            val newZoom = (zoomRatio * scaleFactor).coerceIn(1.0f, maxZoomRatio)
            applyZoom(newZoom)
            val seekZoom = findViewById<SeekBar>(R.id.seekZoom)
            val pct = (((newZoom - 1.0f) / (maxZoomRatio - 1.0f).coerceAtLeast(0.1f)) * 100f).toInt().coerceIn(0, 100)
            seekZoom.progress = pct
        }

        setupControls()
        requestPermissionsIfNeeded()
    }

    private fun effectiveHfovDeg(): Double {
        val halfRad = 0.5 * Math.toRadians(baseHfovDeg)
        return Math.toDegrees(2.0 * atan(tan(halfRad) / zoomRatio.toDouble()))
    }

    private fun renderOverlay(pose: PhoneSkyPose) {
        if (starOverlay.width <= 0 || starOverlay.height <= 0) return
        val frame = catalog.computeSkyFrame(
            utcMillis = pose.utcMillis,
            latDeg = pose.latDeg,
            lonDeg = pose.lonDeg,
            rotationMatrixDeviceToEnu = pose.rotationMatrix,
            camAzimuthDeg = pose.cameraAzimuthDeg,
            camAltitudeDeg = pose.cameraAltitudeDeg,
            viewWidth = starOverlay.width,
            viewHeight = starOverlay.height,
            hfovDeg = effectiveHfovDeg(),
            displayFilter = displayFilter,
            deepSkyObjects = deepSkyObjects,
            targetStarIndex = targetStarIndex,
            targetConstellation = targetConstellation,
            targetSolarBodyId = targetSolarBodyId,
            targetDeepSky = targetDeepSky
        )
        starOverlay.updateFrame(frame, pose, zoomRatio, sensorHelper.isLocked)
    }

    private fun applyZoom(newZoom: Float) {
        zoomRatio = newZoom.coerceIn(1.0f, maxZoomRatio)
        findViewById<TextView>(R.id.tvZoomLabel).text = "Zoom: ${"%.1f".format(zoomRatio)}x"
        camera?.cameraControl?.setZoomRatio(zoomRatio)
        lastPose?.let { renderOverlay(it) }
    }

    private fun setupControls() {
        findViewById<Button>(R.id.btnDisplayFilter).setOnClickListener {
            val labels = arrayOf(
                "Sao sáng (G <= 4.0)",
                "Sao mờ (4.0 < G <= 6.0)",
                "Mặt Trời",
                "Mặt Trăng",
                "Hành tinh (Hệ Mặt Trời)",
                "Thiên hà",
                "Tinh vân",
                "Cụm sao",
                "Hố đen"
            )
            val checked = booleanArrayOf(
                displayFilter.showBrightStars,
                displayFilter.showDimmedStars,
                displayFilter.showSun,
                displayFilter.showMoon,
                displayFilter.showPlanets,
                displayFilter.showGalaxies,
                displayFilter.showNebulae,
                displayFilter.showClusters,
                displayFilter.showBlackHoles
            )
            AlertDialog.Builder(this)
                .setTitle("Chọn đối tượng hiển thị")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("Áp dụng") { _, _ ->
                    displayFilter = DisplayFilter(
                        showBrightStars = checked[0],
                        showDimmedStars = checked[1],
                        showSun = checked[2],
                        showMoon = checked[3],
                        showPlanets = checked[4],
                        showGalaxies = checked[5],
                        showNebulae = checked[6],
                        showClusters = checked[7],
                        showBlackHoles = checked[8]
                    )
                    lastPose?.let { renderOverlay(it) }
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        val btnLock = findViewById<Button>(R.id.btnLockPose)
        btnLock.setOnClickListener {
            sensorHelper.isLocked = !sensorHelper.isLocked
            btnLock.text = if (sensorHelper.isLocked) "Mở khóa" else "Khóa góc"
            lastPose?.let { renderOverlay(it) }
        }

        findViewById<Button>(R.id.btnResetSensor).setOnClickListener {
            sensorHelper.isLocked = false
            btnLock.text = "Khóa góc"
            sensorHelper.resetSensor()
        }

        val proPanel = findViewById<LinearLayout>(R.id.proCameraPanel)
        findViewById<Button>(R.id.btnProCamera).setOnClickListener {
            proPanel.visibility = if (proPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        findViewById<SeekBar>(R.id.seekZoom).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val z = 1.0f + (progress / 100f) * (maxZoomRatio - 1.0f)
                applyZoom(z)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        findViewById<SeekBar>(R.id.seekEv).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val cam = camera ?: return
                val range = cam.cameraInfo.exposureState.exposureCompensationRange
                val step = cam.cameraInfo.exposureState.exposureCompensationStep.toFloat()
                val idx = range.lower + ((progress / 100f) * (range.upper - range.lower)).toInt()
                cam.cameraControl.setExposureCompensationIndex(idx)
                findViewById<TextView>(R.id.tvEvLabel).text = "EV: ${"%.1f".format(idx * step)}"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        val cbPro = findViewById<CheckBox>(R.id.cbManualPro)
        val manualSliders = findViewById<LinearLayout>(R.id.manualProSliders)
        cbPro.setOnCheckedChangeListener { _, isChecked ->
            manualSliders.visibility = if (isChecked) View.VISIBLE else View.GONE
            applyManualExposure(isChecked)
        }

        val seekIso = findViewById<SeekBar>(R.id.seekIso)
        val seekShutter = findViewById<SeekBar>(R.id.seekShutter)
        val proListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && cbPro.isChecked) applyManualExposure(true)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        }
        seekIso.setOnSeekBarChangeListener(proListener)
        seekShutter.setOnSeekBarChangeListener(proListener)

        findViewById<Button>(R.id.btnFindStar).setOnClickListener {
            val indices = catalog.namedStarIndices
            val labels = indices.map { "${catalog.getStarName(it)} (G=${"%.1f".format(catalog.getStarMag(it))})" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Chọn sao để tìm")
                .setItems(labels) { _, which ->
                    clearTargets()
                    targetStarIndex = indices[which]
                    lastPose?.let { renderOverlay(it) }
                }
                .show()
        }

        findViewById<Button>(R.id.btnFindObject).setOnClickListener {
            val categories = arrayOf(
                "Hệ Mặt Trời (Mặt Trời, Mặt Trăng, Hành tinh)",
                "Hố đen (Black Holes)",
                "Thiên hà (Galaxies)",
                "Tinh vân (Nebulae)",
                "Cụm sao (Star Clusters)"
            )
            AlertDialog.Builder(this)
                .setTitle("Chọn nhóm thiên thể")
                .setItems(categories) { _, catIdx ->
                    if (catIdx == 0) {
                        val bodies = listOf(
                            "Sun" to "Mặt Trời (Sun)",
                            "Moon" to "Mặt Trăng (Moon)",
                            "Mercury" to "Sao Thủy (Mercury)",
                            "Venus" to "Sao Kim (Venus)",
                            "Mars" to "Sao Hỏa (Mars)",
                            "Jupiter" to "Sao Mộc (Jupiter)",
                            "Saturn" to "Sao Thổ (Saturn)",
                            "Uranus" to "Sao Thiên Vương (Uranus)",
                            "Neptune" to "Sao Hải Vương (Neptune)"
                        )
                        AlertDialog.Builder(this)
                            .setTitle("Chọn thiên thể Hệ Mặt Trời")
                            .setItems(bodies.map { it.second }.toTypedArray()) { _, bIdx ->
                                clearTargets()
                                targetSolarBodyId = bodies[bIdx].first
                                lastPose?.let { renderOverlay(it) }
                            }
                            .show()
                    } else {
                        val typeFilter = when (catIdx) {
                            1 -> "Hố đen"
                            2 -> "Thiên hà"
                            3 -> "Tinh vân"
                            else -> "Cụm sao"
                        }
                        val filtered = deepSkyObjects.filter { it.type == typeFilter }
                        AlertDialog.Builder(this)
                            .setTitle("Chọn $typeFilter")
                            .setItems(filtered.map { it.name }.toTypedArray()) { _, oIdx ->
                                clearTargets()
                                targetDeepSky = filtered[oIdx]
                                lastPose?.let { renderOverlay(it) }
                            }
                            .show()
                    }
                }
                .show()
        }

        findViewById<Button>(R.id.btnFindConstellation).setOnClickListener {
            val sorted = constellations.sortedBy { it.nameLatin }
            val labels = sorted.map { "${it.nameLatin} (${it.iau}) - ${it.nameEn}" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Chọn chòm sao để tìm")
                .setItems(labels) { _, which ->
                    clearTargets()
                    targetConstellation = sorted[which]
                    lastPose?.let { renderOverlay(it) }
                }
                .show()
        }

        findViewById<Button>(R.id.btnClearTarget).setOnClickListener {
            clearTargets()
            lastPose?.let { renderOverlay(it) }
        }
    }

    private fun clearTargets() {
        targetStarIndex = null
        targetConstellation = null
        targetSolarBodyId = null
        targetDeepSky = null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyManualExposure(enableManual: Boolean) {
        val cam = camera ?: return
        try {
            val cam2Control = Camera2CameraControl.from(cam.cameraControl)
            if (!enableManual) {
                cam2Control.setCaptureRequestOptions(
                    CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        .build()
                )
                return
            }
            val isoPct = findViewById<SeekBar>(R.id.seekIso).progress / 100.0
            val iso = (isoMin + isoPct * (isoMax - isoMin)).toInt().coerceIn(isoMin, isoMax)

            val shutterPct = findViewById<SeekBar>(R.id.seekShutter).progress / 100.0
            val shutterNs = exp(ln(shutterMinNs.toDouble()) + shutterPct * (ln(shutterMaxNs.toDouble()) - ln(shutterMinNs.toDouble()))).toLong()
                .coerceIn(shutterMinNs, shutterMaxNs)

            findViewById<TextView>(R.id.tvIsoLabel).text = "ISO: $iso"
            val denom = (1_000_000_000.0 / shutterNs).coerceAtLeast(1.0)
            findViewById<TextView>(R.id.tvShutterLabel).text =
                if (shutterNs >= 500_000_000L) "Tốc độ: ${"%.1f".format(shutterNs / 1e9)}s" else "Tốc độ: 1/${denom.toInt()}s"

            cam2Control.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    private fun startSensors() {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        sensorHelper.start(hasFine, hasCoarse)
    }

    private fun requestPermissionsIfNeeded() {
        val needed = listOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        startSensors()
        if (needed.isEmpty()) {
            startCamera()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                provider.unbindAll()
                val bound = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                camera = bound

                maxZoomRatio = (bound.cameraInfo.zoomState.value?.maxZoomRatio ?: 6.0f).coerceAtMost(8.0f)
                val c2Info = Camera2CameraInfo.from(bound.cameraInfo)
                c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { r ->
                    isoMin = r.lower
                    isoMax = r.upper
                }
                c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { r ->
                    shutterMinNs = r.lower.coerceAtLeast(1_000_000L)
                    shutterMaxNs = r.upper.coerceAtMost(1_000_000_000L)
                }
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onResume() {
        super.onResume()
        if (::sensorHelper.isInitialized) {
            startSensors()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::sensorHelper.isInitialized) {
            sensorHelper.stop()
        }
    }
}
