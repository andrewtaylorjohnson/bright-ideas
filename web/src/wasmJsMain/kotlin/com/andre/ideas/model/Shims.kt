package com.andre.ideas.model

/** Browser stand-ins for java.lang.System, java.lang.Math and JVM locks (the browser has one thread). */
internal object System {
    fun currentTimeMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
    private val start = kotlin.time.TimeSource.Monotonic.markNow()
    fun nanoTime(): Long = start.elapsedNow().inWholeNanoseconds
}

internal object Math {
    const val PI: Double = kotlin.math.PI
}

internal inline fun <R> synchronized(@Suppress("UNUSED_PARAMETER") lock: Any, block: () -> R): R = block()

/** JVM-only, meaningless with one thread. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
internal annotation class Synchronized
