package mihon.feature.migration.list.cover

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * Tegaki: "Find best covers" on a library selection. Gives each entry MangaDex's or Comick's cover
 * where it is about as sharp as the entry's own (see [BestCover]), without asking; covers the user
 * chose are left alone. The selection is handed over in a file, as it can exceed WorkManager's
 * 10 KB input limit.
 */
class BestCoverJob(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val getManga: GetManga = Injekt.get()
    private val sourceManager: SourceManager = Injekt.get()
    private val bestCover = BestCover()

    override suspend fun doWork(): Result {
        val ids = queueFile(context).takeIf { it.exists() }?.readLines()?.mapNotNull { it.toLongOrNull() }.orEmpty()
        queueFile(context).delete()
        if (ids.isEmpty()) return Result.success()
        setForegroundSafely()

        return withIOContext {
            var done = 0
            var changed = 0
            val lock = Mutex()
            try {
                showProgress(0, ids.size)
                coroutineScope {
                    // A few entries at once: each makes two API searches and downloads up to four images
                    val semaphore = Semaphore(3)
                    ids.map { id ->
                        async {
                            semaphore.withPermit {
                                val updated = try {
                                    findFor(id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    logcat(LogPriority.WARN, e) { "Best cover for $id" }
                                    false
                                }
                                lock.withLock {
                                    done++
                                    if (updated) changed++
                                    showProgress(done, ids.size)
                                }
                            }
                        }
                    }.awaitAll()
                }
                Result.success()
            } catch (e: CancellationException) {
                Result.success()
            } finally {
                context.cancelNotification(Notifications.ID_BEST_COVER_PROGRESS)
                context.notify(Notifications.ID_BEST_COVER_DONE, Notifications.CHANNEL_COMMON) {
                    setSmallIcon(R.drawable.ic_stat_tegaki)
                    setContentTitle(context.stringResource(KMR.strings.action_findBestCovers))
                    setContentText(context.stringResource(KMR.strings.bestCoverJob_done, changed, ids.size))
                    setAutoCancel(true)
                }
            }
        }
    }

    private suspend fun findFor(id: Long): Boolean {
        val manga = getManga.await(id) ?: return false
        if (!manga.favorite || !bestCover.appliesTo(manga)) return false
        val label = sourceManager.getOrStub(manga.source).getNameForMangaInfo()
        val choice = bestCover.find(manga, label, withPreviews = false)
        return bestCover.set(manga, choice)
    }

    private fun progressNotification(done: Int, total: Int) =
        context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setSmallIcon(R.drawable.ic_stat_tegaki)
            setContentTitle(context.stringResource(KMR.strings.bestCoverJob_progress, done, total))
            setProgress(total, done, false)
            setOngoing(true)
            setOnlyAlertOnce(true)
            priority = NotificationCompat.PRIORITY_LOW
        }.build()

    private fun showProgress(done: Int, total: Int) {
        context.notify(Notifications.ID_BEST_COVER_PROGRESS, progressNotification(done, total))
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        Notifications.ID_BEST_COVER_PROGRESS,
        progressNotification(0, 0),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )

    companion object {
        private const val TAG = "BestCover"

        private fun queueFile(context: Context) = File(context.cacheDir, "best_cover_queue.txt")

        /** False when a run is already going. */
        fun start(context: Context, mangaIds: Collection<Long>): Boolean {
            val wm = context.workManager
            if (wm.isRunning(TAG)) return false
            queueFile(context).writeText(mangaIds.joinToString("\n"))
            val request = OneTimeWorkRequestBuilder<BestCoverJob>().addTag(TAG).build()
            wm.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
            return true
        }
    }
}
