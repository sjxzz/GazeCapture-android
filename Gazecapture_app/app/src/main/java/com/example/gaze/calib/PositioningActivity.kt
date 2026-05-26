package com.example.gaze.calib

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.example.gazecapture.R

/**
 * 头位准备页面：仅负责预览相机和进入校准页。
 */
class PositioningActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var btnConfirm: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_positioning)

        previewView = findViewById(R.id.positionPreview)
        btnConfirm = findViewById(R.id.btnConfirmPosition)

        btnConfirm.setOnClickListener {
            // 用户确认头位后进入校准页面。
            val strategy = intent.getStringExtra(EXTRA_CALIBRATION_STRATEGY)
            val intent = Intent(this, CalibrationActivity::class.java).apply {
                putExtra(EXTRA_CALIBRATION_STRATEGY, strategy)
            }
            startActivity(intent)
            finish()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "需要摄像头权限", Toast.LENGTH_SHORT).show()
        }

    // 初始化前置相机预览。
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = androidx.camera.core.Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA, preview)
            } catch (exc: Exception) {
                Log.e("Pos", "Camera bind failed", exc)
            }
        }, ContextCompat.getMainExecutor(this))
    }
}
