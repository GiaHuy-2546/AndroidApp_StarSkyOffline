package com.starsky.offline

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var starOverlay: StarOverlayView
    private lateinit var sensorHelper: PhoneSensorHelper
    private lateinit var catalog: StarCatalog
    private lateinit var constellations: List<Constellation>

    private var hfovDeg = 65.0
    private var includeDimmed = true
    private var targetStarIndex: Int? = null
    private var targetConstellation: Constellation? = null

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
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Lỗi nạp dữ liệu sao")
                .setMessage(e.message ?: e.toString())
                .setPositiveButton("Đóng") { _, _ -> finish() }
                .show()
            return
        }

        sensorHelper = PhoneSensorHelper(this) { pose ->
            if (starOverlay.width <= 0 || starOverlay.height <= 0) return@PhoneSensorHelper
            val frame = catalog.computeSkyFrame(
                utcMillis = pose.utcMillis,
                latDeg = pose.latDeg,
                lonDeg = pose.lonDeg,
                rotationMatrixDeviceToEnu = pose.rotationMatrix,
                camAzimuthDeg = pose.cameraAzimuthDeg,
                camAltitudeDeg = pose.cameraAltitudeDeg,
                viewWidth = starOverlay.width,
                viewHeight = starOverlay.height,
                hfovDeg = hfovDeg,
                includeDimmed = includeDimmed,
                targetStarIndex = targetStarIndex,
                targetConstellation = targetConstellation
            )
            starOverlay.updateFrame(frame, pose)
        }
        hfovDeg = sensorHelper.getRearCameraHorizontalFovDeg()

        setupControls()
        requestPermissionsIfNeeded()
    }

    private fun setupControls() {
        val btnDimmed = findViewById<Button>(R.id.btnToggleDimmed)
        btnDimmed.setOnClickListener {
            includeDimmed = !includeDimmed
            btnDimmed.text = if (includeDimmed) "Sao mờ: BẬT" else "Sao mờ: TẮT"
        }

        findViewById<Button>(R.id.btnFindStar).setOnClickListener {
            val indices = catalog.namedStarIndices
            val labels = indices.map { "${catalog.getStarName(it)} (G=${"%.1f".format(catalog.getStarMag(it))})" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Chọn sao để tìm")
                .setItems(labels) { _, which ->
                    targetStarIndex = indices[which]
                    targetConstellation = null
                }
                .show()
        }

        findViewById<Button>(R.id.btnFindConstellation).setOnClickListener {
            val sorted = constellations.sortedBy { it.nameLatin }
            val labels = sorted.map { "${it.nameLatin} (${it.iau}) - ${it.nameEn}" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Chọn chòm sao để tìm")
                .setItems(labels) { _, which ->
                    targetConstellation = sorted[which]
                    targetStarIndex = null
                }
                .show()
        }

        findViewById<Button>(R.id.btnClearTarget).setOnClickListener {
            targetStarIndex = null
            targetConstellation = null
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

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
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
