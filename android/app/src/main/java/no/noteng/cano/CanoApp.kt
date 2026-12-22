package no.noteng.cano

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import okhttp3.OkHttpClient
import no.noteng.cano.data.Commons
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import no.noteng.cano.data.CanoDatabase
import no.noteng.cano.data.PhotoStore
import no.noteng.cano.data.Repository
import no.noteng.cano.sync.SyncEngine
import java.util.concurrent.TimeUnit

class CanoApp : Application(), ImageLoaderFactory {
    /** Images from Wikimedia Commons need a descriptive User-Agent. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", Commons.USER_AGENT).build())
                }
                .build()
        }
        .crossfade(true)
        .build()

    val database: CanoDatabase by lazy { CanoDatabase.create(this) }
    val photos: PhotoStore by lazy { PhotoStore(this) }
    val sync: SyncEngine by lazy { SyncEngine(database, photos) }
    val repository: Repository by lazy { Repository(database, sync, photos) }
    val reminders: Reminders by lazy { Reminders(this, repository) }

    override fun onCreate() {
        super.onCreate()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, request)
        reminders.rescheduleAsync()
    }
}

/** Background sync of shared trips; does nothing when no trip is shared. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as CanoApp
        app.sync.syncAll()
        // Someone else on a shared trip may have changed the flights.
        app.reminders.reschedule()
        return Result.success()
    }
}
