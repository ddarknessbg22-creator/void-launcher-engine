package com.voidlauncher.engine

/**
 * Marks an exit that the user intentionally triggered (game menu → Quit), so the global crash
 * handler does not show the VOID recovery screen for a normal shutdown.
 */
object VoidExitGate {
    @Volatile
    private var expected = false

    fun mark() { expected = true }

    /** True once, then cleared. */
    fun consumeAndClear(): Boolean {
        val was = expected
        expected = false
        return was
    }
}
