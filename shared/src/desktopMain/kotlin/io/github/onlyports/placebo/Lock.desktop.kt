package io.github.onlyports.placebo

internal actual fun Lock() = object : Lock {
    override fun <T> hold(work: () -> T): T = synchronized(this, work)
}
