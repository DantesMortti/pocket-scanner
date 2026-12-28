package com.klein.pocketscanner.cv

import org.opencv.android.OpenCVLoader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe initializer for bundled OpenCV 4.10 native library.
 * Gracefully reports false on local JVM unit tests where Android native .so libraries aren't loaded.
 */
object OpenCvBridge {
    private val attempted = AtomicBoolean(false)
    @Volatile
    private var loaded = false

    fun ensureInitialized(): Boolean {
        if (loaded) return true
        if (attempted.compareAndSet(false, true)) {
            loaded = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        }
        return loaded
    }
}
