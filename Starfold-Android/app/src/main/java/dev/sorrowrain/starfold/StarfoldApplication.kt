package dev.sorrowrain.starfold

import android.app.Application
import dev.sorrowrain.starfold.services.AppIconState
import dev.sorrowrain.starfold.services.AppIconSwitcher
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.CrashReportStore
import dev.sorrowrain.starfold.services.DataStore

class StarfoldApplication : Application() {
    internal lateinit var appIconState: AppIconState
        private set
    lateinit var dataStore: DataStore
        private set

    override fun onCreate() {
        super.onCreate()
        appIconState = AppIconState(AppIconSwitcher(this))
        CrashReportStore.install(this)
        CoverImageManager.imageLoader(this)
        dataStore = DataStore(this)
        dataStore.launchBootstrap()
    }
}
