package dev.andromancer.launcher

internal val macModel: RequestModel? = null

internal suspend fun macDefinition(request: String, previous: Definition?): Definition =
    throw java.io.IOException("Mac inference is unavailable in release builds.")

internal suspend fun macForm(message: String): String =
    throw java.io.IOException("Mac inference is unavailable in release builds.")
