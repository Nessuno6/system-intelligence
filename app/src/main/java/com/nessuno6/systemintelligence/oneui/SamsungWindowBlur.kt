// Live background blur for a WINDOW (dialog/popup/overlay) on One UI â€” 3-tier system (references/05 Â§C).
// Tier 1 Android cross-window blur â†’ Tier 2 Samsung semSetBlurInfo (reflection) â†’ Tier 3 solid card.
package com.nessuno6.systemintelligence.oneui

import android.app.Dialog
import android.os.Build
import android.util.Log
import android.view.View
import android.view.WindowManager
import java.util.function.Consumer
import kotlin.math.roundToInt

enum class BlurTier { Android, Samsung, Solid }

/** Samsung's private blur API, looked up once by reflection. Missing anything = unavailable. Never crashes. */
internal object SemBlur {
    private val info = runCatching { Class.forName("android.view.SemBlurInfo") }.getOrNull()
    private val builder = runCatching { Class.forName("android.view.SemBlurInfo\$Builder") }.getOrNull()
    private val windowMode = runCatching { info!!.getField("BLUR_MODE_WINDOW").getInt(null) }.getOrNull()
    private val set = runCatching { View::class.java.getMethod("semSetBlurInfo", info) }.getOrNull()
    val available get() = info != null && builder != null && windowMode != null && set != null

    const val RADIUS_PX = 300                                  // Quick Settings' radius (Samsung range)
    private val BGCA = floatArrayOf(0.10f, 0.18f, 0.85f)       // Quick Settings' colour adjustment
    var colorAdjustmentMissing = false; private set
    private var lastRadius = -1

    /** radius <= 0 removes the blur â€” only call that AFTER the window is gone (never while visible). */
    fun apply(view: View, radius: Int, cornerPx: Float): Boolean = runCatching {
        if (!available) return false
        if (radius == lastRadius) return true                  // only call when the value changes
        if (radius <= 0) { set!!.invoke(view, null); lastRadius = radius; return true }
        val b = builder!!.getConstructor(Int::class.javaPrimitiveType).newInstance(windowMode)
        call(b, "setRadius", radius)
        call(b, "setBackgroundCornerRadius", cornerPx)
        runCatching { call(b, "setBGColorAdjustment", BGCA[0], BGCA[1], BGCA[2]) }
            .onFailure { colorAdjustmentMissing = true }
        set!!.invoke(view, builder.getMethod("build").invoke(b))
        lastRadius = radius
        true
    }.getOrElse { e -> Log.w("OneUiBlur", "Samsung blur failed: ${e.javaClass.simpleName} (BGCA missing=$colorAdjustmentMissing)"); false }

    private fun call(target: Any, name: String, vararg v: Number) {
        val m = target.javaClass.methods.first { it.name == name && it.parameterTypes.size == v.size }
        m.invoke(target, *m.parameterTypes.mapIndexed { i, t ->
            when (t) { Float::class.javaPrimitiveType -> v[i].toFloat(); Int::class.javaPrimitiveType -> v[i].toInt(); else -> v[i] }
        }.toTypedArray())
    }
}

/** Pure helpers â€” unit-test these. */
object BlurMath {
    fun chooseTier(crossWindowEnabled: Boolean, samsungAvailable: Boolean, forced: BlurTier? = null): BlurTier =
        forced ?: when { crossWindowEnabled -> BlurTier.Android; samsungAvailable -> BlurTier.Samsung; else -> BlurTier.Solid }

    /** Map an Android blur radius (px) to Samsung's range; never 0 while visible. */
    fun samsungRadius(androidPx: Float, androidMaxPx: Float, fade: Float = 1f): Int =
        (androidPx / androidMaxPx * SemBlur.RADIUS_PX * fade).roundToInt().coerceAtLeast(1)

    /** Thin cards smear: full blur when >60% of the card height shows, none below 30%. */
    fun heightFade(visibleFraction: Float): Float = ((visibleFraction - 0.30f) / 0.30f).coerceIn(0f, 1f)
}

/**
 * Attach to a Dialog BEFORE show(). The dialog window must use a transparent background drawable whose
 * getOutline() returns the card's rounded rect (corners of the blur come from it).
 */
class OneUiWindowBlur(
    private val dialog: Dialog,
    private val androidRadiusPx: Int,
    private val cornerPx: Float,
    private val onTier: (BlurTier) -> Unit,       // restyle: Samsung tier â†’ no rim/border, QS-like; Solid â†’ 0.92â€“0.98 fill
    private val forcedTier: BlurTier? = null,      // debug toggle
) {
    private val wm = dialog.context.getSystemService(WindowManager::class.java)
    private var listener: Consumer<Boolean>? = null

    fun install() {
        val w = dialog.window ?: return
        w.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        apply()
        if (Build.VERSION.SDK_INT >= 31) {
            val l = Consumer<Boolean> { apply() }
            wm.addCrossWindowBlurEnabledListener(dialog.context.mainExecutor, l)
            listener = l
        }
        dialog.setOnDismissListener {
            if (Build.VERSION.SDK_INT >= 31) listener?.let { wm.removeCrossWindowBlurEnabledListener(it) }
        }
    }

    private fun apply() {
        val w = dialog.window ?: return
        val cross = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        when (val tier = BlurMath.chooseTier(cross, SemBlur.available, forcedTier)) {
            BlurTier.Android -> { if (Build.VERSION.SDK_INT >= 31) w.setBackgroundBlurRadius(androidRadiusPx); onTier(tier) }
            BlurTier.Samsung -> { if (SemBlur.apply(w.decorView, SemBlur.RADIUS_PX, cornerPx)) onTier(tier) else onTier(BlurTier.Solid) }
            BlurTier.Solid -> { if (Build.VERSION.SDK_INT >= 31) w.setBackgroundBlurRadius(0); onTier(tier) }
        }
    }
}


