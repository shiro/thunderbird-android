package com.fsck.k9.backends

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.app.AlarmManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.api.ScheduledAlarm
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger

private const val TAG = "AndroidBackendAlarmScheduler"

private const val ALARM_ACTION = "com.fsck.k9.backends.INEXACT_ALARM"
private const val EXTRA_ALARM_ID = "alarmId"

/**
 * [BackendAlarmScheduler] using inexact [AlarmManager.setAndAllowWhileIdle] alarms, so no exact alarm permission is
 * needed. Unlike [AndroidAlarmManager] it supports any number of concurrent alarms.
 */
class AndroidBackendAlarmScheduler(
    private val context: Context,
    private val alarmManager: AlarmManager,
    private val logger: Logger,
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackendAlarmScheduler {
    private val coroutineScope = CoroutineScope(backgroundDispatcher)
    private val nextAlarmId = AtomicInteger(0)
    private val callbacks = ConcurrentHashMap<Int, () -> Unit>()

    init {
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val alarmId = intent?.getIntExtra(EXTRA_ALARM_ID, -1) ?: -1
                    val callback = callbacks.remove(alarmId)
                    if (callback == null) {
                        logger.warn(tag = TAG) { "Alarm triggered but 'callback' was null" }
                    } else {
                        coroutineScope.launch {
                            callback.invoke()
                        }
                    }
                }
            },
            IntentFilter(ALARM_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun schedule(delayMs: Long, callback: () -> Unit): ScheduledAlarm {
        val alarmId = nextAlarmId.incrementAndGet()
        val intent = Intent(ALARM_ACTION).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_ALARM_ID, alarmId)
        }
        // A distinct request code per alarm keeps concurrent alarms from replacing each other
        val pendingIntent = PendingIntentCompat.getBroadcast(
            context,
            alarmId,
            intent,
            PendingIntent.FLAG_ONE_SHOT,
            false,
        )!!

        callbacks[alarmId] = callback
        AlarmManagerCompat.setAndAllowWhileIdle(
            alarmManager,
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delayMs,
            pendingIntent,
        )

        return ScheduledAlarm {
            if (callbacks.remove(alarmId) != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        }
    }
}
