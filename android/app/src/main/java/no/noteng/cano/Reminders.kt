package no.noteng.cano

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import no.noteng.cano.data.Repository
import no.noteng.cano.data.Transport
import java.time.format.DateTimeFormatter

/** "Leave by" reminders for trips where they are switched on: an hour before and at the time.
 *  Alarms are inexact (no exact-alarm permission), so they may come a few minutes late. */
class Reminders(private val context: Context, private val repo: Repository) {
    private val prefs = context.getSharedPreferences("cano", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun enabled(tripId: String) = prefs.getBoolean("remind_$tripId", false)

    fun setEnabled(tripId: String, on: Boolean) {
        prefs.edit().putBoolean("remind_$tripId", on).apply()
        rescheduleAsync()
    }

    fun rescheduleAsync() {
        scope.launch { runCatching { reschedule() } }
    }

    suspend fun reschedule() {
        val alarms = context.getSystemService(AlarmManager::class.java)
        prefs.getStringSet(KEY_CODES, emptySet()).orEmpty().forEach { alarms.cancel(pending(it.toInt(), null)) }
        val codes = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        for ((trip, transport) in repo.tripsWithTransport()) {
            if (!enabled(trip.id)) continue
            Transport.plans(transport).forEachIndexed { index, plan ->
                val leave = plan.leaveBy ?: plan.beThereBy ?: return@forEachIndexed
                val what = listOfNotNull(plan.leg.number, plan.leg.to?.code ?: plan.leg.to?.name).joinToString(" ").ifEmpty { trip.title }
                val where = plan.leg.from?.code ?: plan.leg.from?.name ?: ""
                val text = if (plan.leaveBy != null)
                    context.getString(R.string.remind_leave_text, clock.format(leave), where, what)
                else context.getString(R.string.remind_be_there_text, where, clock.format(leave), what)
                listOf(
                    leave.minusHours(1) to context.getString(R.string.remind_soon_title, trip.title),
                    leave to context.getString(R.string.remind_now_title, trip.title),
                ).forEachIndexed { k, (at, title) ->
                    val millis = at.toInstant().toEpochMilli()
                    if (millis <= now) return@forEachIndexed
                    val code = "${trip.id}|$index|$k".hashCode()
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending(code, title to text))
                    codes += code.toString()
                }
            }
        }
        prefs.edit().putStringSet(KEY_CODES, codes).apply()
    }

    private fun pending(code: Int, content: Pair<String, String>?): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION)
        content?.let { intent.putExtra(EXTRA_TITLE, it.first).putExtra(EXTRA_TEXT, it.second).putExtra(EXTRA_ID, code) }
        return PendingIntent.getBroadcast(
            context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION = "no.noteng.cano.REMIND"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_ID = "id"
        const val CHANNEL = "departures"
        private const val KEY_CODES = "alarm_codes"

        fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                val done = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try { (context.applicationContext as CanoApp).reminders.reschedule() } finally { done.finish() }
                }
            }
            Reminders.ACTION -> show(context, intent)
        }
    }

    private fun show(context: Context, intent: Intent) {
        if (!Reminders.canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(Reminders.CHANNEL, context.getString(R.string.remind_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val text = intent.getStringExtra(Reminders.EXTRA_TEXT) ?: return
        val notification = NotificationCompat.Builder(context, Reminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(intent.getStringExtra(Reminders.EXTRA_TITLE))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(intent.getIntExtra(Reminders.EXTRA_ID, 1), notification) }
    }
}
