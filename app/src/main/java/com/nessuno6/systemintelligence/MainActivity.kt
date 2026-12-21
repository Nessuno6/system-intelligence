package com.nessuno6.systemintelligence

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
                SystemIntelligenceRoot(vm)
            }
        }
    }
}
