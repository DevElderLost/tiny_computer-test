package com.example.tiny_computer

import android.app.Application
import android.content.Context
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.core.TinyPrefs
import com.example.tiny_computer.core.VulkanDrivers
import me.weishu.reflection.Reflection

class MainApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        TinyEnv.init(this)
        TinyPrefs.init(this)
        // Turnip Mesa tambahan dari APK (assets/linux_turnip) masuk ke daftar driver Linux; idempoten, di luar thread utama.
        Thread { runCatching { VulkanDrivers.installBundledLinux(this) } }.start()
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        Reflection.unseal(base)
    }
}
