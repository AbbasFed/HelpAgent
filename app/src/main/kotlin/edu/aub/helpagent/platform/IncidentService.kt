package edu.aub.helpagent.platform

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import edu.aub.helpagent.AppGraph
import edu.aub.helpagent.R
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.ports.Scheduler
import edu.aub.helpagent.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Scheduler = coroutine timers inside a foreground service (survives the activity) plus an
 * AlarmManager alarm for the retry (survives doze and process death). Both just submit events
 * to the coordinator; they never touch the LLM, so retries keep working if the model stalls.
 */
class AndroidScheduler(private val context: Context) : Scheduler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var retryJob: Job? = null
    private val timerJobs = mutableMapOf<String, Job>()

    private fun submit(e: Event) = AppGraph.get(context).coordinator.submit(e)

    override fun scheduleRetry(dueAtMillis: Long, contactId: String?) {
        cancelRetry()
        val delayMs = (dueAtMillis - System.currentTimeMillis()).coerceAtLeast(0)
        retryJob = scope.launch { delay(delayMs); submit(Event.RetryDue(contactId)) }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = AlarmReceiver.retryIntent(context, contactId)
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, dueAtMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, dueAtMillis, pi)
            }
        }
        IncidentService.ensureRunning(context)
    }

    override fun cancelRetry() {
        retryJob?.cancel(); retryJob = null
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(AlarmReceiver.retryIntent(context, null))
        AlarmReceiver.lastRetryFiredAt = 0L
    }

    override fun scheduleTimer(timerId: String, endsAtMillis: Long) {
        cancelTimer(timerId)
        val delayMs = (endsAtMillis - System.currentTimeMillis()).coerceAtLeast(0)
        timerJobs[timerId] = scope.launch { delay(delayMs); submit(Event.TimerFinished(timerId)) }
        IncidentService.ensureRunning(context)
    }

    override fun cancelTimer(timerId: String) { timerJobs.remove(timerId)?.cancel() }

    override fun cancelAll() {
        cancelRetry()
        timerJobs.values.forEach { it.cancel() }
        timerJobs.clear()
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Debounce: the coroutine timer in the service usually fires first; avoid a double retry.
        val now = System.currentTimeMillis()
        if (now - lastRetryFiredAt < 5_000) return
        lastRetryFiredAt = now
        val graph = AppGraph.get(context)
        if (graph.store.current.retry != null) graph.coordinator.submit(Event.RetryDue(intent.getStringExtra("contactId")))
    }

    companion object {
        @Volatile var lastRetryFiredAt = 0L
        fun retryIntent(context: Context, contactId: String?): PendingIntent =
            PendingIntent.getBroadcast(
                context, 1001,
                Intent(context, AlarmReceiver::class.java).putExtra("contactId", contactId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

/** Keeps the process alive while an incident is active and watches cellular service state. */
class IncidentService : Service() {
    private var telephony: TelephonyManager? = null
    private var listener: PhoneStateListener? = null
    private var lastSignal: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText("Timers and call retries are running offline.")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(1, notification)
        } catch (e: Exception) {
            // Android 12+ refuses this when the service is restarted in the background (e.g. after the app was
            // killed for memory). Crashing here would take the whole app down; timers and retries use alarms
            // anyway, and the service is started again when the app is next opened.
            android.util.Log.w("HelpAgent", "incident service not started in the background: ${e.message}")
            stopSelf(); return
        }
        watchSignal()
    }

    @Suppress("DEPRECATION")
    private fun watchSignal() {
        telephony = getSystemService(TelephonyManager::class.java)
        listener = object : PhoneStateListener() {
            override fun onServiceStateChanged(serviceState: ServiceState?) {
                val available = serviceState?.state == ServiceState.STATE_IN_SERVICE && !DebugToggles.simulateNoSignal
                if (lastSignal != available) {
                    lastSignal = available
                    AppGraph.get(this@IncidentService).coordinator.submit(Event.SignalChanged(available))
                }
            }
        }
        runCatching { telephony?.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        runCatching { telephony?.listen(listener, PhoneStateListener.LISTEN_NONE) }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "incident"
        fun ensureRunning(context: Context) {
            runCatching { context.startForegroundService(Intent(context, IncidentService::class.java)) }
        }
        fun stop(context: Context) { context.stopService(Intent(context, IncidentService::class.java)) }
    }
}
