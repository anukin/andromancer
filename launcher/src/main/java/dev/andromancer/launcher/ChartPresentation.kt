package dev.andromancer.launcher

/** A zero-based positive bar would hide a loss. Keep the signed amounts and group actions visible. */
internal fun ChartResult.displayStyle(requested: ChartStyle): ChartStyle =
    if (requested == ChartStyle.BARS && buckets.any { it.value.startsWith('-') }) ChartStyle.TABLE else requested
