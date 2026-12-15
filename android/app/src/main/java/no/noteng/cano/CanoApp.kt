package no.noteng.cano

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import no.noteng.cano.data.CanoDatabase
import no.noteng.cano.data.Repository
import no.noteng.cano.sync.SyncEngine
import java.util.concurrent.TimeUnit

class CanoApp : Application() {
    val database: CanoDatabase by lazy { CanoDatabase.create(this) }
    val sync: SyncEngine by lazy { SyncEngine(database) }
    val repository: Repository by lazy { Repository(database, sync) }

    override fun onCreate() {
        super.onCreate()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** Background sync of shared trips; does nothing when no trip is shared. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as CanoApp).sync.syncAll()
        return Result.success()
    }
}
