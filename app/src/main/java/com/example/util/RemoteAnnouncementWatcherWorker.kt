package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MainActivity
import com.example.R
import com.example.data.remote.RemoteAnnouncement
import com.example.data.remote.RemoteAnnouncementManager
import java.util.concurrent.TimeUnit

/**
 * Vérifie périodiquement en arrière-plan (et à l'ouverture) le serveur d'annonces gratuit
 * (Cloudflare Worker) sans Firebase. Lorsqu'une nouvelle annonce active est détectée,
 * affiche uniquement une notification Android système (sans pop-up dans l'application).
 */
class RemoteAnnouncementWatcherWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private const val TAG = "RemoteAnnouncementWatch"
        private const val WORK_NAME = "SamRemoteAnnouncementWatcher"
        private const val CHANNEL_ID = "sam_remote_announcements_v1"
        private const val CHANNEL_NAME = "Annonces Sam AI"
        private const val BASE_NOTIFICATION_ID = 840000
        const val EXTRA_ANNOUNCEMENT_ID = "extra_announcement_id"
        const val EXTRA_ANNOUNCEMENT_LINK = "extra_announcement_link"

        private val lastForegroundCheckMs = java.util.concurrent.atomic.AtomicLong(0L)

        fun schedule(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()

                val request = PeriodicWorkRequestBuilder<RemoteAnnouncementWatcherWorker>(
                    15, TimeUnit.MINUTES
                )
                    .setConstraints(constraints)
                    .build()

                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
            } catch (t: Throwable) {
                Log.d(TAG, "Planification ignorée silencieusement: ${t.message}")
            }
        }

        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
            } catch (_: Throwable) {
            }
        }

        suspend fun checkAndNotifyNow(context: Context, forceCheck: Boolean = false) {
            try {
                val now = System.currentTimeMillis()
                val prev = lastForegroundCheckMs.get()
                if (!forceCheck && (now - prev) < 20_000L) {
                    return
                }
                lastForegroundCheckMs.set(now)

                val appCtx = context.applicationContext
                if (!SmartNotificationManager.areSystemNotificationsEnabled(appCtx)) {
                    return
                }
                val announcement = RemoteAnnouncementManager.fetchAnnouncementForNotification(appCtx)
                    ?: return
                if (postLocalAnnouncementNotification(appCtx, announcement)) {
                    RemoteAnnouncementManager.saveLastNotifiedId(appCtx, announcement.id)
                }
            } catch (t: Throwable) {
                Log.d(TAG, "Vérification annonce ignorée: ${t.message}")
            }
        }

        private fun postLocalAnnouncementNotification(
            context: Context,
            announcement: RemoteAnnouncement
        ): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ActivityCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    return false
                }

                val notificationManager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        ?: return false

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Annonces importantes publiées pour les utilisateurs de Sam AI"
                        enableLights(true)
                        lightColor = 0xFFD4AF37.toInt()
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 220, 120, 220)
                        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                        setSound(
                            soundUri,
                            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
                        )
                    }
                    notificationManager.createNotificationChannel(channel)
                }

                val intent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("sam-ai://announcement"),
                    context,
                    MainActivity::class.java
                ).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_ANNOUNCEMENT_ID, announcement.id)
                    if (announcement.lien.isNotBlank()) {
                        putExtra(EXTRA_ANNOUNCEMENT_LINK, announcement.lien)
                    }
                }

                val pendingIntent = PendingIntent.getActivity(
                    context,
                    BASE_NOTIFICATION_ID + announcement.id,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )

                val largeIcon = try {
                    BitmapFactory.decodeResource(context.resources, R.drawable.sam_ai_logo)
                } catch (_: Throwable) {
                    null
                }

                val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.sam_ai_logo)
                    .setColor(0xFFD4AF37.toInt())
                    .setContentTitle(announcement.titre)
                    .setContentText(announcement.message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(announcement.message))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setContentIntent(pendingIntent)
                    .setAutoCancel(true)

                if (largeIcon != null) {
                    builder.setLargeIcon(largeIcon)
                }

                NotificationManagerCompat.from(context).notify(
                    BASE_NOTIFICATION_ID + announcement.id,
                    builder.build()
                )
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    override suspend fun doWork(): Result {
        checkAndNotifyNow(context, forceCheck = true)
        return Result.success()
    }
}
