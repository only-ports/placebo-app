package io.github.onlyports.placebo

import platform.Foundation.NSRecursiveLock

internal actual fun Lock() = object : Lock {
    private val lock = NSRecursiveLock()

    override fun <T> hold(work: () -> T): T {
        lock.lock()
        try {
            return work()
        } finally {
            lock.unlock()
        }
    }
}
