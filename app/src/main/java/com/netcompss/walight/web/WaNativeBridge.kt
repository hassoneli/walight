package com.netcompss.walight.web

object WaNativeBridge {

    @Volatile
    private var librariesLoaded = false

    fun start(dataDir: String, port: Int): Int {
        if (!librariesLoaded) {
            synchronized(this) {
                if (!librariesLoaded) {
                    System.loadLibrary("wacore")
                    System.loadLibrary("walight_jni")
                    librariesLoaded = true
                }
            }
        }
        return nativeStart(dataDir, port)
    }

    private external fun nativeStart(dataDir: String, port: Int): Int
}
