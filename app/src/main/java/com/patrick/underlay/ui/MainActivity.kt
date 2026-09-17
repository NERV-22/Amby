package com.patrick.underlay.ui

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.patrick.underlay.data.PlaybackController
import com.patrick.underlay.service.PlaybackService

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val audioGranted = result[Manifest.permission.READ_MEDIA_AUDIO] ?: hasAudioPermission()
            PlaybackController.setAudioPermission(audioGranted)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        PlaybackController.setAudioPermission(hasAudioPermission())
        requestPermissionsIfNeeded()
        maybeAskDndAccess()

        setContent {
            AmbyTheme {
                UnderlayScreen(
                    onRequestBatteryExemption = { requestBatteryExemption() },
                    isBatteryExempt = { isIgnoringBatteryOptimizations() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Files may have been added to Music/Ambient/ while we were away.
        PlaybackController.refreshLibrary()
        // If a session is active, re-post the card so it moves onto the current
        // channel — e.g. the DND-bypass one, if access was just granted.
        if (PlaybackController.state.value.isActive) {
            runCatching {
                startService(
                    Intent(this, PlaybackService::class.java)
                        .setAction(PlaybackService.ACTION_REPOST)
                )
            }
        }
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val wanted = buildList {
            if (!hasAudioPermission()) add(Manifest.permission.READ_MEDIA_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    // The card is a priority channel that bypasses Do Not Disturb, but that only
    // takes effect once the user grants Amby DND access. Prompt once.
    private var dndAsked = false
    private fun maybeAskDndAccess() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm == null || nm.isNotificationPolicyAccessGranted || dndAsked) return
        dndAsked = true
        AlertDialog.Builder(this)
            .setTitle("Show on the lock screen during Do Not Disturb")
            .setMessage(
                "To keep Amby's controls on the lock screen while a sleep or " +
                    "reading mode is on, allow Amby “Do Not Disturb access” on the next screen."
            )
            .setPositiveButton("Allow") { _, _ ->
                runCatching {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    @Suppress("BatteryLife")
    private fun requestBatteryExemption() {
        if (isIgnoringBatteryOptimizations()) return
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
