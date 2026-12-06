package com.example.tiny_computer

import android.app.Application
import android.content.Context
import com.example.tiny_computer.core.FreedrenoGl
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.core.TinyPrefs
import com.example.tiny_computer.core.VulkanDrivers
import com.example.tiny_computer.core.ZinkDri3
import me.weishu.reflection.Reflection

class MainApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        TinyEnv.init(this)
        TinyPrefs.init(this)
        // Proses ":x11" (server X Termux:X11) tidak perlu memasang driver bawaan; itu urusan proses utama
        if (Application.getProcessName().endsWith(":x11")) return
        // Turnip Mesa tambahan dari APK (assets/linux_turnip) masuk ke daftar driver Linux; idempoten, di luar thread utama.
        Thread { runCatching { VulkanDrivers.installBundledLinux(this) } }.start()
        // Freedreno OpenGL bawaan APK (assets/linux_freedreno_gl); hanya dipasang ke daftar, tetap mati sampai dipilih.
        Thread { runCatching { FreedrenoGl.installBundled(this) } }.start()
        // Zink custom (DRI3) bawaan APK (assets/linux_zink_dri3); dipakai otomatis bila ada, Zink rootfs tetap sebagai fallback.
        Thread { runCatching { ZinkDri3.installBundled(this) } }.start()
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        Reflection.unseal(base)
    }
}
