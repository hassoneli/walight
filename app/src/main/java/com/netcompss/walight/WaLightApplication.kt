package com.netcompss.walight

import android.app.Application
import com.netcompss.walight.service.WaNotificationHelper
import com.netcompss.walight.web.WaWebController

class WaLightApplication : Application() {

    lateinit var waController: WaWebController
        private set

    override fun onCreate() {
        super.onCreate()
        WaNotificationHelper.ensureChannels(this)
        waController = WaWebController(applicationContext)
    }
}
