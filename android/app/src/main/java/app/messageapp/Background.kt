package app.messageapp

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Sends and fetches in the background. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = App.of(applicationContext)
        val done = app.spaces().map { it.sync() }
        app.notifier.refresh()
        if (inputData.getBoolean("woken", false)) {
            if (done.first()) app.notifier.clearMaybe() else if (runAttemptCount == 0) app.notifier.maybe()
        }
        // The regular check comes back by itself.
        return if (done.all { it } || tags.contains(REGULAR)) Result.success() else Result.retry()
    }

    companion object {
        private const val REGULAR = "regular"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun now(context: Context, woken: Boolean = false) {
            val work = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(online)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .setInputData(workDataOf("woken" to woken))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(if (woken) "woken" else "send", ExistingWorkPolicy.REPLACE, work)
        }

        /** Checks about every 15 minutes, in case a signal is lost or the Pi was off for long. */
        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).addTag(REGULAR).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(REGULAR, ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}

/** Lets the test partner write while the app is closed. */
class PartnerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = App.of(applicationContext)
        val space = app.test.value ?: return@withContext Result.success()
        try {
            space.partnerWrites("text")
        } catch (e: Exception) {
            return@withContext Result.failure()
        }
        space.sync()
        app.notifier.refresh()
        Result.success()
    }

    companion object {
        fun later(context: Context, seconds: Long) {
            WorkManager.getInstance(context)
                .enqueue(OneTimeWorkRequestBuilder<PartnerWorker>().setInitialDelay(seconds, TimeUnit.SECONDS).build())
        }
    }
}

/** Google's wake-up signal. It is empty: the app fetches the message from the Pi. */
class WakeService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) = SyncWorker.now(this, woken = true)

    override fun onNewToken(token: String) = Push.register(App.of(this), token)
}

object Push {
    /** Does nothing until the setup code has brought the Firebase values. */
    fun start(app: App) {
        app.scope.launch(Dispatchers.IO) {
            val v = app.main.pushValues ?: return@launch
            if (app.main.phase.value != Phase.Ready) return@launch
            try {
                if (FirebaseApp.getApps(app).isEmpty()) {
                    FirebaseApp.initializeApp(
                        app,
                        FirebaseOptions.Builder().setApiKey(v.getString("apiKey")).setApplicationId(v.getString("appId"))
                            .setProjectId(v.getString("projectId")).setGcmSenderId(v.getString("senderId")).build(),
                    )
                }
                FirebaseMessaging.getInstance().token.addOnSuccessListener { register(app, it) }
            } catch (e: Exception) {
                Log.w("push", "not started: ${e.javaClass.simpleName}")
            }
        }
    }

    fun register(app: App, token: String) {
        app.scope.launch(Dispatchers.IO) { runCatching { app.main.registerPush(token) } }
    }
}
