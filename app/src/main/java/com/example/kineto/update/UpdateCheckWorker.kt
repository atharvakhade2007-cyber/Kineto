package com.example.kineto.update

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Background release check; always succeeds quietly so it never retries in a loop. */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        runCatching { UpdateChecker.checkForUpdates(applicationContext) }
        return Result.success()
    }
}
