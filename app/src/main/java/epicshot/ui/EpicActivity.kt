package epicshot.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import epicshot.service.EpicService
import epicshot.service.EpicSession
import org.staacks.alpharemote.MainActivity
import org.staacks.alpharemote.R
import org.staacks.alpharemote.ui.settings.CompanionDeviceHelper

class EpicActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val session = EpicSession.get(this)

        setContent {
            val context = LocalContext.current
            MaterialTheme(if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                var paired by remember { mutableStateOf(true) }
                var problem by remember { mutableStateOf<String?>(null) }
                LifecycleResumeEffect(Unit) {
                    paired = runCatching { CompanionDeviceHelper.getAssociation(context).isNotEmpty() }.getOrDefault(false)
                    onPauseOrDispose { }
                }
                val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    problem = missingPermission()
                    if (problem == null) EpicService.start(this)
                }

                Scaffold(bottomBar = {
                    NavigationBar {
                        listOf("Home" to "◉", "Live" to "∿", "Log" to "≡", "Settings" to "⚙").forEachIndexed { i, (name, icon) ->
                            NavigationBarItem(tab == i, { tab = i }, icon = { Text(icon) }, label = { Text(name) })
                        }
                    }
                }) { padding ->
                    val modifier = Modifier.padding(padding)
                    when (tab) {
                        0 -> HomeScreen(
                            session, paired, problem, modifier,
                            onStart = { permissions.launch(PERMISSIONS) },
                            onStop = { EpicService.stop(this) },
                            onRemote = { page ->
                                startActivity(
                                    Intent(this, MainActivity::class.java).putExtra(MainActivity.NAVIGATE_TO_INTENT_EXTRA, page)
                                )
                            },
                        )
                        1 -> LiveScreen(session, modifier)
                        2 -> LogScreen(session, modifier)
                        else -> SettingsScreen(session, modifier)
                    }
                }
            }
        }
    }

    /** Text for the user when the session cannot start, else null. Notifications are optional. */
    private fun missingPermission(): String? {
        fun denied(p: String) = ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED
        val dryRun = EpicSession.get(this).config.value?.dryRun != false
        return when {
            denied(Manifest.permission.CAMERA) -> "Epic Shot needs the camera permission. You can allow it in Android's app settings."
            !dryRun && denied(Manifest.permission.BLUETOOTH_CONNECT) ->
                "Taking photos needs the nearby devices permission. You can allow it in Android's app settings."
            else -> null
        }
    }

    private companion object {
        val PERMISSIONS = listOfNotNull(
            Manifest.permission.CAMERA,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 },
        ).toTypedArray()
    }
}

val REMOTE_PAGE = R.id.navigation_camera
val PAIRING_PAGE = R.id.navigation_settings
