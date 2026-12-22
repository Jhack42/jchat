package com.example.jchat.data.update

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
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.jchat.BuildConfig
import com.example.jchat.MainActivity
import com.example.jchat.R
import java.util.concurrent.TimeUnit

class UpdateCheckWorker(
    context: Context,
    workerParameters: WorkerParameters
) : CoroutineWorker(context, workerParameters) {
    override suspend fun doWork(): Result = try {
        val result = GithubReleaseService().checkForUpdate(BuildConfig.VERSION_NAME)
        if (result.updateAvailable) {
            notifyIfAllowed(result.release)
        }
        Result.success()
    } catch (exception: kotlinx.coroutines.CancellationException) {
        throw exception
    } catch (_: java.io.IOException) {
        Result.retry()
    } catch (_: IllegalArgumentException) {
        Result.failure()
    }

    private fun notifyIfAllowed(release: GithubRelease) {
        val lastNotifiedTag = applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_NOTIFIED_TAG, null)
        if (lastNotifiedTag == release.tagName) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return

        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Actualizaciones de JChat",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            UPDATE_NOTIFICATION_ID,
            Intent(applicationContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        NotificationManagerCompat.from(applicationContext).notify(
            UPDATE_NOTIFICATION_ID,
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.mipmap.jchat_logo)
                .setContentTitle("Actualización disponible")
                .setContentText("JChat ${release.tagName} ya está disponible.")
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("JChat ${release.tagName} ya está disponible. Abre Ajustes > Actualizaciones para instalarla.")
                )
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
        )
        applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_NOTIFIED_TAG, release.tagName)
            .apply()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "jchat-periodic-update-check"
        private const val STARTUP_WORK_NAME = "jchat-startup-update-check"
        private const val CHANNEL_ID = "jchat_updates"
        private const val UPDATE_NOTIFICATION_ID = 2401
        private const val PREFERENCES_NAME = "jchat_update_notifications"
        private const val KEY_LAST_NOTIFIED_TAG = "last_notified_tag"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
            )
            WorkManager.getInstance(context).enqueueUniqueWork(
                STARTUP_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                    .setConstraints(constraints)
                    .build()
            )
        }
    }
}
