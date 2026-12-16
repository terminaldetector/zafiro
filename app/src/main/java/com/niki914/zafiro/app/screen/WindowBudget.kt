package com.niki914.zafiro.app.screen

import android.app.ActivityManager
import android.content.Context

internal fun windowBudget(context: Context, allocated: Int): Int {
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
    val (width, height) = virtualDisplaySize(context)
    return freeWindows(allocated, width, height, memory.availMem, memory.threshold, memory.lowMemory)
}

// Re-evaluate inside the allocation mutex. Reserve a margin above Android's low-memory
// threshold for the foreground app. This is an estimate, not a promise of renderer capacity.
internal fun freeWindows(
    allocated: Int, width: Int, height: Int, available: Long, threshold: Long, lowMemory: Boolean,
): Int {
    if (lowMemory || width <= 0 || height <= 0 || available <= threshold || allocated >= 12) return 0
    val mib = 1024L * 1024
    val headroom = (available - threshold - 192 * mib).coerceAtLeast(0)
    val perDisplay = width.toLong() * height * 4 * 5 + 96 * mib
    return minOf((12 - allocated).toLong(), headroom / perDisplay).toInt()
}
