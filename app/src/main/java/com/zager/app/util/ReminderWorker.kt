package com.zager.app.util

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class ReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val title = inputData.getString(KEY_TITLE) ?: "Nhắc nhở Zager"
        val note = inputData.getString(KEY_NOTE) ?: "Đã đến giờ thực hiện lời nhắc của bạn."
        val id = inputData.getInt(KEY_ID, 2026)
        NotificationHelper.showReminderNotification(applicationContext, title, note, id)
        return Result.success()
    }

    companion object {
        const val KEY_TITLE = "title"
        const val KEY_NOTE = "note"
        const val KEY_ID = "reminder_id"
    }
}
