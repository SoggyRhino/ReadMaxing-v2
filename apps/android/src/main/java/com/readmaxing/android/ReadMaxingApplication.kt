package com.readmaxing.android

import android.app.Application
import android.content.Context
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadMaxingLibraryImpl

class AppContainer(context: Context) {
    val library: ReadMaxingLibrary = ReadMaxingLibraryImpl.create(context)
}

class ReadMaxingApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
