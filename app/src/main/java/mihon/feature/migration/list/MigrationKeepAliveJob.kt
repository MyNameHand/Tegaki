package mihon.feature.migration.list

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR

/**
 * Tegaki: keeps the app running while a bulk migration matches or migrates, so it carries on when
 * the user switches to another app. The work itself stays in [MigrationListScreenModel]; this only
 * holds a foreground service with a progress notification for as long as [MigrationKeepAlive]
 * reports progress. Without it Android freezes the app soon after it leaves the screen, and the
 * source searches in flight time out.
 */
class MigrationKeepAliveJob(private val context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (MigrationKeepAlive.progress.value == null) return Result.success()
        setForegroundSafely()
        try {
            MigrationKeepAlive.progress
                .takeWhile { it != null }
                .collect { it?.let(::showProgress) }
        } finally {
            context.cancelNotification(Notifications.ID_MIGRATION_PROGRESS)
        }
        MigrationKeepAlive.consumeMatchingDone()?.let(::showMatchingDone)
        return Result.success()
    }

    private fun showProgress(progress: MigrationKeepAlive.Progress) {
        context.notify(Notifications.ID_MIGRATION_PROGRESS, progressNotification(progress))
    }

    private fun progressNotification(progress: MigrationKeepAlive.Progress?) =
        context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setSmallIcon(R.drawable.ic_stat_tegaki)
            if (progress != null) {
                val title = if (progress.migrating) {
                    KMR.strings.migrationKeepAlive_migrating
                } else {
                    KMR.strings.migrationKeepAlive_matching
                }
                setContentTitle(context.stringResource(title, progress.done, progress.total))
                setProgress(progress.total, progress.done, false)
            }
            setContentIntent(openApp())
            setOngoing(true)
            setOnlyAlertOnce(true)
            priority = NotificationCompat.PRIORITY_LOW
        }.build()

    /** Only worth a notification when the user isn't looking at the list already. */
    private fun showMatchingDone(done: MigrationKeepAlive.MatchingDone) {
        val inForeground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (inForeground) return
        context.notify(Notifications.ID_MIGRATION_DONE, Notifications.CHANNEL_COMMON) {
            setSmallIcon(R.drawable.ic_stat_tegaki)
            setContentTitle(context.stringResource(KMR.strings.migrationKeepAlive_matchingDone))
            setContentText(context.stringResource(KMR.strings.migrationKeepAlive_matchingDoneText, done.found, done.total))
            setContentIntent(openApp())
            setAutoCancel(true)
        }
    }

    /** Back to the app as it was left, on the migration list. */
    private fun openApp(): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: return null
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        Notifications.ID_MIGRATION_PROGRESS,
        progressNotification(MigrationKeepAlive.progress.value),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )

    companion object {
        private const val TAG = "MigrationKeepAlive"

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<MigrationKeepAliveJob>().addTag(TAG).build()
            // Appended, so a run that is just ending can't swallow the next one
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}

/** What a running bulk migration reports to [MigrationKeepAliveJob]. */
object MigrationKeepAlive {
    data class Progress(val migrating: Boolean, val done: Int, val total: Int)

    data class MatchingDone(val found: Int, val total: Int)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress = _progress.asStateFlow()

    @Volatile
    private var matchingDone: MatchingDone? = null

    /** Null when nothing is running: the keep-alive then ends. */
    fun update(context: Context, progress: Progress?) {
        val was = _progress.value
        _progress.value = progress
        if (progress != null && was == null) MigrationKeepAliveJob.start(context)
    }

    /** Matching has finished; told to the user if they are elsewhere. */
    fun matchingFinished(found: Int, total: Int) {
        matchingDone = MatchingDone(found, total)
    }

    fun consumeMatchingDone(): MatchingDone? = matchingDone.also { matchingDone = null }
}
