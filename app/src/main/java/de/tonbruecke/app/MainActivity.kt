package de.tonbruecke.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import de.tonbruecke.app.ui.AppScreen
import de.tonbruecke.app.ui.TonbrueckeTheme

class MainActivity : ComponentActivity() {

    private var micGranted by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        micGranted = result[Manifest.permission.RECORD_AUDIO] ?: micGranted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        micGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        setContent {
            TonbrueckeTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .systemBarsPadding()
                ) {
                    AppScreen(
                        hasMicPermission = micGranted,
                        onRequestPermission = { requestPermissions() }
                    )
                }
            }
        }

        if (!micGranted) requestPermissions()
    }

    private fun requestPermissions() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        permissionLauncher.launch(needed.toTypedArray())
    }

    override fun onDestroy() {
        super.onDestroy()
        // Die Kette laeuft bewusst weiter, solange der Vordergrund-Dienst aktiv ist.
        val live = AudioEngine.status.value
        if (!live.recording && !live.monitoring) {
            AudioService.stop(this)
        }
    }
}
