package com.fsck.k9.backend.api

/**
 * Schedules inexact one-shot callbacks, e.g. push retry timers.
 *
 * Unlike `Object.wait()` or `Thread.sleep()` the delay keeps counting while the device is in deep sleep, and the
 * callback wakes the device up. The callback may be deferred in Doze. No exact alarm permission is required.
 */
interface BackendAlarmScheduler {
    /** Invokes [callback] on a background thread after about [delayMs] milliseconds. */
    fun schedule(delayMs: Long, callback: () -> Unit): ScheduledAlarm
}

fun interface ScheduledAlarm {
    fun cancel()
}
