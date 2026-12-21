// Samsung elastic spring curves (elastic_5 â€¦ elastic_90) as Compose Easing.
// Copy assets/interpolators/el_N.txt into res/raw/oneui_elastic_N.txt (or paste the string) and parse once.
// Peaks: 5â†’1.020, 10â†’1.032, 20â†’1.053, 30â†’1.068, 40â†’1.088, 50â†’1.116, 60â†’1.153, 70â†’1.203, 80â†’1.273, 90â†’1.370.
package com.nessuno6.systemintelligence.oneui

import androidx.compose.animation.core.Easing

/** Parses "M x,y L x,y â€¦" path data (the only commands these files use); x is normalised to 0..1. */
class SampledPathEasing(pathData: String) : Easing {
    private val xs: FloatArray
    private val ys: FloatArray
    init {
        val nums = Regex("-?\\d*\\.?\\d+(?:[eE]-?\\d+)?").findAll(pathData).map { it.value.toFloat() }.toList()
        val px = nums.filterIndexed { i, _ -> i % 2 == 0 }
        val py = nums.filterIndexed { i, _ -> i % 2 == 1 }
        val maxX = px.last()
        xs = FloatArray(px.size) { px[it] / maxX }
        ys = FloatArray(py.size) { py[it] }
    }
    override fun transform(fraction: Float): Float {
        if (fraction <= 0f) return ys.first()
        if (fraction >= 1f) return 1f
        var i = 1
        while (i < xs.size && xs[i] < fraction) i++
        val x0 = xs[i - 1]; val x1 = xs[i]
        val t = if (x1 == x0) 0f else (fraction - x0) / (x1 - x0)
        return ys[i - 1] + (ys[i] - ys[i - 1]) * t
    }
}
// Usage: val elastic50 = remember { SampledPathEasing(context.resources.openRawResource(R.raw.oneui_elastic_50).bufferedReader().readText()) }
//        animateFloatAsState(target, tween(990, easing = elastic50))   // elastic_50 spans â‰ˆ990ms


