package com.example.tiny_computer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Menjaga bilah sistem (status bar + tombol navigasi Android) tetap tersembunyi di jendela dialog / dropdown.
 *
 * MainActivity menyembunyikan bilah sistem hanya untuk jendela Activity-nya. Dialog dan popup Compose (AlertDialog,
 * Dialog, DropdownMenu) adalah jendela Android terpisah yang mengambil fokus, dan sistem memakai pengaturan bilah
 * milik jendela yang sedang fokus, jadi tombol navigasi muncul lagi dan tidak mau hilang. Panggil fungsi ini di dalam
 * isi dialog/dropdown.
 *
 * Dialog: jendelanya tidak lagi menyesuaikan diri dengan inset bilah sistem (decorFitsSystemWindows = false), supaya
 * kartu dialog tidak bergeser sedikit pun walau bilah sempat muncul; bilah disembunyikan segera dan disembunyikan lagi
 * setiap jendela dialog mendapat fokus kembali (mis. setelah dropdown di dalam dialog menutup).
 * Dropdown/popup: popup yang mengambil fokus membuat jendela induknya (Activity atau dialog) kehilangan fokus dan bilah
 * muncul, jadi saat popup terbuka dan tertutup bilah jendela induk ikut disembunyikan.
 */
@Composable
fun ImmersiveWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            ImmersiveHosts.push(dialogWindow)
            WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
            hideBars(dialogWindow)
            val vto = view.viewTreeObserver
            val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) hideBars(dialogWindow) }
            vto.addOnWindowFocusChangeListener(onFocus)
            onDispose {
                ImmersiveHosts.remove(dialogWindow)
                if (vto.isAlive) vto.removeOnWindowFocusChangeListener(onFocus)
            }
        } else {
            hidePopupBars(view)
            hideHostBars(view)
            // popup tertutup: jendela induk mendapat fokus lagi, sembunyikan bilahnya sekali lagi
            onDispose { Handler(Looper.getMainLooper()).post { hideHostBars(view) } }
        }
    }
}

/** Jendela dialog yang sedang terbuka (paling atas di akhir), supaya popup di dalam dialog bisa ikut menyembunyikan bilahnya. */
private object ImmersiveHosts {
    private val dialogs = ArrayList<Window>()
    fun push(w: Window) { dialogs += w }
    fun remove(w: Window) { dialogs.remove(w) }
    fun top(): Window? = dialogs.lastOrNull()
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun hideBars(window: Window?) {
    if (window == null) return
    WindowInsetsControllerCompat(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

/** Activity dan dialog paling atas di bawah popup ini. */
private fun hideHostBars(view: View) {
    hideBars(view.context.findActivity()?.window)
    hideBars(ImmersiveHosts.top())
}

/** Popup tidak punya Window yang bisa dijangkau: memakai controller view-nya sendiri. */
private fun hidePopupBars(view: View) {
    if (Build.VERSION.SDK_INT >= 30) {
        view.windowInsetsController?.let {
            it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(android.view.WindowInsets.Type.systemBars())
        }
    } else {
        @Suppress("DEPRECATION")
        view.rootView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }
}
