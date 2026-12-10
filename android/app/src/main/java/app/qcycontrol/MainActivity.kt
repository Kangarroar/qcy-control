package app.qcycontrol

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import app.qcycontrol.ui.Actions
import app.qcycontrol.ui.MainScreen
import app.qcycontrol.ui.QcyTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPermissions()) viewModel.start() else viewModel.permissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bar icons must stay light regardless of the phone's theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val actions = Actions(
            refresh = viewModel::refresh,
            noiseMode = viewModel::setNoiseMode,
            scene = viewModel::setScene,
            level = viewModel::setLevel,
            gameMode = viewModel::setGameMode,
            wear = viewModel::setWearDetection,
            promptVolume = viewModel::setPromptVolume,
            sleepMode = viewModel::setSleepMode,
            touch = viewModel::setTouchAction,
            multipoint = viewModel::setMultipoint,
            ldac = viewModel::setLdac,
            messageShown = viewModel::messageShown,
            controlAnywhere = viewModel::setControlAnywhere,
        )
        setContent {
            QcyTheme {
                val ui by viewModel.ui.collectAsState()
                MainScreen(ui, actions)
            }
        }
    }

    // Bluetooth runs only while the app is visible; that is the whole battery strategy.
    override fun onStart() {
        super.onStart()
        if (isDemo()) {
            viewModel.showDemo()
            return
        }
        if (hasPermissions()) viewModel.start() else requestPermissions.launch(permissions)
    }

    /** Debug builds only: `adb shell am start -n app.qcycontrol/.MainActivity --ez demo true` renders sample state. */
    private fun isDemo() = intent.getBooleanExtra("demo", false) &&
        (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onStop() {
        viewModel.stop()
        super.onStop()
    }

    private fun hasPermissions() = permissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }
}
