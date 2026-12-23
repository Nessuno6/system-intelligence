package com.nessuno6.systemintelligence

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nessuno6.systemintelligence.oneui.OneUi
import com.nessuno6.systemintelligence.oneui.OneUiCapsuleButton
import com.nessuno6.systemintelligence.oneui.OneUiTheme
import com.nessuno6.systemintelligence.ui.SystemIntelligenceRoot
import com.nessuno6.systemintelligence.ui.SystemIntelligenceViewModel

class MainActivity : FragmentActivity() {

    private var pendingAiSettingsSection by mutableStateOf<String?>(null)

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Permission result handled automatically by ModelDownloadService */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeAiSettingsIntent(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            OneUiTheme {
                val vm: SystemIntelligenceViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                var isUnlocked by remember { mutableStateOf(!state.appLockEnabled) }
                var authError by remember { mutableStateOf("") }

                // Keep screen protected whenever screenPrivacyLock is ON OR while App Lock is engaged
                LaunchedEffect(state.screenPrivacyLock, state.appLockEnabled, isUnlocked) {
                    val shouldSecure = state.screenPrivacyLock || (state.appLockEnabled && !isUnlocked)
                    if (shouldSecure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

                // Re-lock automatically whenever the user leaves the app
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner, state.appLockEnabled) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> vm.refreshAll()
                            Lifecycle.Event.ON_STOP -> if (state.appLockEnabled) isUnlocked = false
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                // Auto-prompt biometrics when locked
                LaunchedEffect(state.appLockEnabled, isUnlocked) {
                    if (state.appLockEnabled && !isUnlocked) {
                        promptBiometricUnlock(
                            onSuccess = {
                                authError = ""
                                isUnlocked = true
                            },
                            onError = { msg -> authError = msg },
                        )
                    }
                }

                if (state.appLockEnabled && !isUnlocked) {
                    OneUiAppLockScreen(
                        errorMessage = authError,
                        onUnlockClick = {
                            promptBiometricUnlock(
                                onSuccess = {
                                    authError = ""
                                    isUnlocked = true
                                },
                                onError = { msg -> authError = msg },
                            )
                        },
                    )
                } else {
                    SystemIntelligenceRoot(
                        viewModel = vm,
                        initialOpenSection = pendingAiSettingsSection,
                        onConsumeInitialSection = { pendingAiSettingsSection = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeAiSettingsIntent(intent)
    }

    private fun consumeAiSettingsIntent(intent: Intent?) {
        if (intent?.action == IndexedFilesProvider.ACTION_OPEN_AI_SETTINGS) {
            pendingAiSettingsSection = intent.getStringExtra("section").orEmpty()
        }
    }

    private fun promptBiometricUnlock(
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // If device has no lock screen configured, allow access with note
            onSuccess()
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock System Intelligence")
            .setSubtitle("Verify your identity to access your private on-device index")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }
}

@Composable
private fun OneUiAppLockScreen(
    errorMessage: String,
    onUnlockClick: () -> Unit,
) {
    val c = OneUi.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(c.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp)) // ONEUI-FALLBACK
            }
            Spacer(Modifier.height(20.dp))
            Text("System Intelligence Locked", style = OneUi.type.toolbarTitle, color = c.onSurface, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                text = errorMessage.ifBlank { "Use your fingerprint, face, or PIN to unlock your private index." },
                style = OneUi.type.body,
                color = c.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            OneUiCapsuleButton(text = "Unlock", onClick = onUnlockClick)
        }
    }
}
