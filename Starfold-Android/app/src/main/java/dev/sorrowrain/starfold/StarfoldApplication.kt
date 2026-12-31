package dev.sorrowrain.starfold

import android.app.Application
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.CrashReportStore
import dev.sorrowrain.starfold.services.DataStore

class StarfoldApplication : Application() {
    lateinit var dataStore: DataStore
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReportStore.install(this)
        CoverImageManager.imageLoader(this)
        dataStore = DataStore(this)
        dataStore.launchBootstrap()
    }
}
