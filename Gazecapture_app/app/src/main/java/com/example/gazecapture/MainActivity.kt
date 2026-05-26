package com.example.gazecapture

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.gaze.calib.CalibrationStrategy
import com.example.gaze.calib.EXTRA_CALIBRATION_STRATEGY
import com.example.gaze.calib.PositioningActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val btnAffine = findViewById<Button>(R.id.btnStrategyAffine)
        val btnMinmax = findViewById<Button>(R.id.btnStrategyMinmax)

        btnAffine.setOnClickListener {
            val intent = Intent(this, PositioningActivity::class.java).apply {
                putExtra(EXTRA_CALIBRATION_STRATEGY, CalibrationStrategy.AFFINE.name)
            }
            startActivity(intent)
        }

        btnMinmax.setOnClickListener {
            val intent = Intent(this, PositioningActivity::class.java).apply {
                putExtra(EXTRA_CALIBRATION_STRATEGY, CalibrationStrategy.MINMAX.name)
            }
            startActivity(intent)
        }
    }
}