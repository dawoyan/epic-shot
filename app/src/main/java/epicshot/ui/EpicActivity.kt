package epicshot.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import epicshot.core.status.Fix
import epicshot.gemma.GemmaState
import epicshot.gemma.SharedGemma
import epicshot.service.EpicService
import epicshot.service.EpicSession
import kotlinx.coroutines.launch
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
                var phone by remember { mutableStateOf(PhoneState()) }
                var problem by remember { mutableStateOf<String?>(null) }
                LifecycleResumeEffect(Unit) {
                    phone = readPhoneState()
                    if (phone.gemmaFound && session.gemma.value in setOf(GemmaState.NoAccess, GemmaState.NoFile)) EpicService.connectGemma(context)
                    onPauseOrDispose { }
                }
                val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    problem = missingPermission()
                    if (problem == null) EpicService.start(this)
                }

                val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    phone = readPhoneState()
                    if (!granted) problem = "Allow nearby devices for Epic Shot in Android's app settings."
                }
                fun openRemote(page: Int) =
                    startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.NAVIGATE_TO_INTENT_EXTRA, page))
                val fix: (Fix) -> Unit = { what ->
                    when (what) {
                        Fix.REAL_PHOTOS -> session.scope.launch {
                            session.config.value?.let { session.settings.save(it.copy(dryRun = false)) }
                        }
                        Fix.ALLOW_BLUETOOTH -> bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        Fix.PAIR -> openRemote(PAIRING_PAGE)
                    }
                }

                Scaffold(bottomBar = {
                    NavigationBar {
                        listOf("Home" to "◉", "Live" to "∿", "Photos" to "♡", "Log" to "≡", "Settings" to "⚙").forEachIndexed { i, (name, icon) ->
                            NavigationBarItem(tab == i, { tab = i }, icon = { Text(icon) }, label = { Text(name) })
                        }
                    }
                }) { padding ->
                    val modifier = Modifier.padding(padding)
                    when (tab) {
                        0 -> HomeScreen(
                            session, phone, problem, modifier,
                            onStart = { permissions.launch(PERMISSIONS) },
                            onStop = { EpicService.stop(this) },
                            onRemote = ::openRemote,
                            onFix = fix,
                            onAllowFiles = ::openFileAccess,
                        )
                        1 -> LiveScreen(session, phone, modifier, fix)
                        2 -> PhotosScreen(session, modifier)
                        3 -> LogScreen(session, modifier)
                        else -> SettingsScreen(session, modifier)
                    }
                }
            }
        }
    }

    private fun readPhoneState() = PhoneState(
        paired = runCatching { CompanionDeviceHelper.getAssociation(this).isNotEmpty() }.getOrDefault(false),
        bluetoothAllowed = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
        filesAllowed = SharedGemma.allowed(),
        gemmaFound = SharedGemma.file() != null,
    )

    private fun openFileAccess() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri()))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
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

/** What Android currently allows, read each time the app is opened. */
data class PhoneState(
    val paired: Boolean = true,
    val bluetoothAllowed: Boolean = true,
    val filesAllowed: Boolean = true,
    val gemmaFound: Boolean = true,
)

val REMOTE_PAGE = R.id.navigation_camera
val PAIRING_PAGE = R.id.navigation_settings
