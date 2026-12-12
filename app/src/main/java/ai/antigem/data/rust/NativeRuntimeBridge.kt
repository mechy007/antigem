package ai.antigem.data.rust

/**
 * The Android-facing boundary to AntiGem's portable Rust runtime.
 *
 * The app remains usable if the native library is unavailable (for example, when a developer
 * explicitly skips the Rust build). Callers must check [isAvailable] and must never interpret a
 * missing native runtime as an authorization or budget approval.
 */
object NativeRuntimeBridge {
    private val loaded: Boolean = try {
        System.loadLibrary("antigem_android_bridge")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    val isAvailable: Boolean
        get() = loaded

    /** Returns a small capability/version document from the loaded Rust library, or null if unavailable. */
    fun runtimeInfo(): String? =
        if (loaded) runCatching { nativeRuntimeInfo() }.getOrNull() else null

    /**
     * Evaluates a model context-window request in the Rust token-intelligence crate.
     * Both arguments are JSON objects matching ModelContextWindow and RequestEnvelope.
     * The result is JSON; malformed input is returned as an error object, never treated as allowed.
     */
    fun evaluateContextWindow(
        contextJson: String,
        requestJson: String,
        allowUnknownLimitWithWarning: Boolean = false
    ): String? = if (loaded) {
        runCatching {
            nativeEvaluateContextWindow(contextJson, requestJson, allowUnknownLimitWithWarning)
        }.getOrNull()
    } else {
        null
    }

    @JvmStatic
    private external fun nativeRuntimeInfo(): String

    @JvmStatic
    private external fun nativeEvaluateContextWindow(
        contextJson: String,
        requestJson: String,
        allowUnknown: Boolean
    ): String
}
