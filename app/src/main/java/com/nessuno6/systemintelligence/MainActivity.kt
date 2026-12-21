package com.nessuno6.systemintelligence

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nessuno6.systemintelligence.oneui.OneUiTheme
import com.nessuno6.systemintelligence.ui.SystemIntelligenceRoot
import com.nessuno6.systemintelligence.ui.SystemIntelligenceViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OneUiTheme {
                val vm: SystemIntelligenceViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                LaunchedEffect(state.screenPrivacyLock) {
                    if (state.screenPrivacyLock) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
                SystemIntelligenceRoot(vm)
            }
        }
    }
}
