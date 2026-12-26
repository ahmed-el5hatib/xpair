package com.el5hatib.xpair

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var endpoint: TextView
    private lateinit var control: TextView
    private lateinit var devices: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var controlButton: Button
    private lateinit var forgetButton: Button
    private lateinit var controlSwitch: SwitchCompat

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                CaptureService.start(this, result.resultCode, data)
                status.postDelayed({ refresh() }, 400)
            } else {
                toast(getString(R.string.consent_cancelled))
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        status = findViewById(R.id.tv_status)
        endpoint = findViewById(R.id.tv_endpoint)
        control = findViewById(R.id.tv_control)
        devices = findViewById(R.id.tv_devices)
        startButton = findViewById(R.id.btn_start)
        stopButton = findViewById(R.id.btn_stop)
        controlButton = findViewById(R.id.btn_control)
        forgetButton = findViewById(R.id.btn_forget)
        controlSwitch = findViewById(R.id.switch_control)

        startButton.setOnClickListener { requestCapture() }
        stopButton.setOnClickListener { CaptureService.stop(this); status.postDelayed({ refresh() }, 300) }
        controlButton.setOnClickListener { openAccessibilitySettings() }
        forgetButton.setOnClickListener { confirmForget() }

        controlSwitch.isChecked = Device.prefs(this).getBoolean("control_enabled", true)
        controlSwitch.setOnCheckedChangeListener { _, checked ->
            ControlBridge.enabledByUser = checked
            Device.prefs(this).edit().putBoolean("control_enabled", checked).apply()
            CaptureService.notifyControlChanged()
            refresh()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        ControlBridge.enabledByUser = Device.prefs(this).getBoolean("control_enabled", true)
        refresh()
    }

    private fun requestCapture() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast(getString(R.string.accessibility_hint))
        } catch (e: Exception) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            } catch (e2: Exception) {
                toast(getString(R.string.accessibility_manual))
            }
        }
    }

    private fun confirmForget() {
        val store = PairingStore(this)
        val list = store.devices()
        if (list.isEmpty()) {
            toast(getString(R.string.no_paired))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.forget_title))
            .setMessage(getString(R.string.forget_message, list.joinToString(", ") { it.second.ifEmpty { it.first } }))
            .setPositiveButton(getString(R.string.forget_confirm)) { _, _ ->
                store.clear()
                CaptureService.notifyControlChanged()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refresh() {
        val running = CaptureService.isRunning()
        status.text = getString(if (running) R.string.status_sharing else R.string.status_idle)
        startButton.isEnabled = !running
        stopButton.isEnabled = running

        val ip = Device.ipAddress()
        endpoint.text = if (ip != null) {
            getString(R.string.endpoint_value, ip, Proto.DEFAULT_PORT)
        } else {
            getString(R.string.endpoint_offline)
        }

        val accessibility = ControlBridge.isEnabled(this)
        control.text = when {
            !accessibility -> getString(R.string.control_off)
            !controlSwitch.isChecked -> getString(R.string.control_paused)
            else -> getString(R.string.control_on)
        }
        controlButton.isEnabled = !accessibility
        controlButton.text = getString(if (accessibility) R.string.control_enabled_button else R.string.enable_control)

        val store = PairingStore(this)
        val list = store.devices()
        devices.text = if (list.isEmpty()) {
            getString(R.string.no_paired)
        } else {
            getString(R.string.paired_list, list.joinToString("\n") { "- " + it.second.ifEmpty { it.first } })
        }
        forgetButton.isEnabled = list.isNotEmpty()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
