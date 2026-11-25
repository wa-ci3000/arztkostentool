package de.arztkosten.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Keine Cloud-Anbindung: persistenter lokaler Android-Job pro Rechnung und Kostenträger. */
object ReminderScheduler {
    private const val CHANNEL_ID = "arztkosten_erstattungen"
    private fun workName(id: Long, payer: String) = "erstattung_${id}_$payer"
    private fun notificationId(id: Long, payer: String) = workName(id, payer).hashCode()

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Erstattungserinnerungen",
                NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Erinnerungen an offene Erstattungen nach einem Monat"
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    fun cancel(context: Context, id: Long) {
        val manager = WorkManager.getInstance(context)
        for (payer in listOf("beihilfe", "pkv")) {
            manager.cancelUniqueWork(workName(id, payer))
            NotificationManagerCompat.from(context).cancel(notificationId(id, payer))
        }
    }

    fun sync(context: Context) {
        val manager = WorkManager.getInstance(context)
        val now = System.currentTimeMillis()
        InvoiceDb(context).use { db ->
            for (invoice in db.all()) {
                for (payer in listOf("beihilfe", "pkv")) {
                    val open = if (payer == "beihilfe") invoice.bhOpen else invoice.pkvOpen
                    val name = workName(invoice.id, payer)
                    if (open <= 0 || db.reminderSent(invoice.id, payer)) {
                        manager.cancelUniqueWork(name)
                        if (open <= 0) NotificationManagerCompat.from(context).cancel(notificationId(invoice.id, payer))
                        continue
                    }
                    val due = runCatching {
                        LocalDate.parse(invoice.date).plusMonths(1)
                            .atTime(10, 0).atZone(ZoneId.systemDefault())
                            .toInstant().toEpochMilli()
                    }.getOrNull() ?: continue
                    val delay = (due - now).coerceAtLeast(0L)
                    val request = OneTimeWorkRequestBuilder<ReimbursementReminderWorker>()
                        .setInputData(Data.Builder()
                            .putLong("invoiceId", invoice.id)
                            .putString("payer", payer)
                            .build())
                        .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                        .build()
                    manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
                }
            }
        }
    }

    internal fun postIfUnpaid(context: Context, id: Long, payer: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return

        InvoiceDb(context).use { db ->
            val invoice = db.all().firstOrNull { it.id == id } ?: return
            if (db.reminderSent(id, payer)) return
            val open = if (payer == "beihilfe") invoice.bhOpen else invoice.pkvOpen
            if (open <= 0) return

            createChannel(context)
            val message = if (payer == "beihilfe")
                "Hast du das Geld von der Beihilfe für diesen Beleg bereits erhalten?"
                else "Hast du das Geld von der Krankenkasse für diesen Beleg bereits erhalten?"
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("invoiceId", id)
            }
            val pending = PendingIntent.getActivity(context, notificationId(id, payer), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notice = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Arztkosten – Erstattung offen")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            try {
                NotificationManagerCompat.from(context).notify(notificationId(id, payer), notice)
                db.markReminderSent(id, payer)
            } catch (_: SecurityException) {
                // Keine Freigabe: Beim nächsten Öffnen kann erneut geplant werden.
            }
        }
    }
}

class ReimbursementReminderWorker(
    context: Context, params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong("invoiceId", -1)
        val payer = inputData.getString("payer") ?: return Result.failure()
        if (id < 0 || payer !in listOf("beihilfe", "pkv")) return Result.failure()
        ReminderScheduler.postIfUnpaid(applicationContext, id, payer)
        return Result.success()
    }
}
