package io.github.onlyports.placebo

/** One at a time. Whoever has it may take it again. */
internal interface Lock {
    fun <T> hold(work: () -> T): T
}

internal expect fun Lock(): Lock
