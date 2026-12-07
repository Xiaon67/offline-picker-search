package com.khronos.pickersearch

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.khronos.pickersearch.data.AppPrefs
import com.khronos.pickersearch.data.SearchDatabase
import com.khronos.pickersearch.indexer.IndexingStateHolder
import com.khronos.pickersearch.indexer.IndexingWorker

class PickerSearchApp : Application() {

    lateinit var database: SearchDatabase
        private set

    lateinit var prefs: AppPrefs
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = SearchDatabase(this)
        prefs = AppPrefs(this)
        IndexingStateHolder.refreshStats(database)
        createNotificationChannel()

        if (prefs.isAutoIndexEnabled()) {
            IndexingWorker.enableAutoIndexing(this)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            INDEXING_CHANNEL_ID,
            getString(R.string.indexing_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.indexing_channel_desc)
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val INDEXING_CHANNEL_ID = "offline_picker_indexing"

        @Volatile
        lateinit var instance: PickerSearchApp
            private set
    }
}
