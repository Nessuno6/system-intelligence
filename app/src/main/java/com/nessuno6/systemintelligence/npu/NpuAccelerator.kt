package com.nessuno6.systemintelligence.npu

import android.os.Build
import java.io.File

enum class NpuVendor(val displayName: String) {
    QUALCOMM("Qualcomm Hexagon NPU"),
    MEDIATEK("MediaTek APU NPU"),
    GOOGLE_TENSOR("Google Tensor TPU"),
    SAMSUNG_EXYNOS("Samsung Exynos NPU"),
    GENERIC("On-Device CPU/GPU Fallback"),
}

data class NpuInfo(
    val vendor: NpuVendor,
    val socName: String,
    val isDedicatedNpu: Boolean,
    val detail: String,
)

/**
 * Detects Qualcomm Hexagon NPU and MediaTek APU NPU hardware on the current device.
 * AICore (ML Kit GenAI EmbeddingGemma) routes inference onto these NPUs automatically.
 */
object NpuAccelerator {

    fun detect(): NpuInfo {
        val manufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MANUFACTURER.orEmpty()
        } else {
            ""
        }
        val model = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            ""
        }
        val hardware = Build.HARDWARE.orEmpty()
        val board = Build.BOARD.orEmpty()
        val cpuInfo = readCpuInfoSummary()
        val combined = "$manufacturer $model $hardware $board $cpuInfo".lowercase()

        return when {
            combined.contains("qti") ||
                combined.contains("qualcomm") ||
                combined.contains("snapdragon") ||
                combined.contains("sm8") ||
                combined.contains("sm7") ||
                combined.contains("qcom") -> {
                val soc = model.ifBlank { hardware.ifBlank { "Snapdragon" } }
                NpuInfo(
                    vendor = NpuVendor.QUALCOMM,
                    socName = "Qualcomm $soc",
                    isDedicatedNpu = true,
                    detail = "Hexagon HTP NPU via AICore (INT8/FP16)",
                )
            }

            combined.contains("mediatek") ||
                combined.contains("mt68") ||
                combined.contains("mt69") ||
                combined.contains("dimensity") -> {
                val soc = model.ifBlank { hardware.ifBlank { "Dimensity" } }
                NpuInfo(
                    vendor = NpuVendor.MEDIATEK,
                    socName = "MediaTek $soc",
                    isDedicatedNpu = true,
                    detail = "MediaTek APU NeuroPilot NPU via AICore",
                )
            }

            combined.contains("tensor") || combined.contains("gs201") || combined.contains("zuma") -> {
                val soc = model.ifBlank { "Tensor" }
                NpuInfo(
                    vendor = NpuVendor.GOOGLE_TENSOR,
                    socName = "Google $soc",
                    isDedicatedNpu = true,
                    detail = "Tensor Edge TPU via AICore",
                )
            }

            combined.contains("exynos") || combined.contains("s5e") -> {
                val soc = model.ifBlank { hardware.ifBlank { "Exynos" } }
                NpuInfo(
                    vendor = NpuVendor.SAMSUNG_EXYNOS,
                    socName = "Samsung $soc",
                    isDedicatedNpu = true,
                    detail = "Exynos NPU via AICore",
                )
            }

            else -> {
                val soc = model.ifBlank { hardware.ifBlank { Build.MODEL } }
                NpuInfo(
                    vendor = NpuVendor.GENERIC,
                    socName = soc,
                    isDedicatedNpu = false,
                    detail = "No Qualcomm/MediaTek NPU detected — FTS5 + CPU fallback",
                )
            }
        }
    }

    private fun readCpuInfoSummary(): String = runCatching {
        File("/proc/cpuinfo").useLines { lines ->
            lines.filter {
                it.startsWith("Hardware", ignoreCase = true) ||
                    it.startsWith("model name", ignoreCase = true)
            }.take(3).joinToString(" ")
        }
    }.getOrDefault("")
}
