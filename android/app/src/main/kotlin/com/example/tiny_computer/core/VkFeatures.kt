package com.example.tiny_computer.core

import android.util.Log
import java.io.File

/**
 * Lapisan Vulkan VK_LAYER_TINY_features (extra/vkfeatures): melaporkan multiViewport sebagai tersedia untuk Turnip Linux
 * di kontainer. Turnip Adreno 610 melaporkan multiViewport = false, sedangkan DXVK mewajibkannya untuk D3D11 (tanpa itu:
 * "Maximum supported feature level: 0" dan jendela game hitam). Vortek sudah melakukan hal yang sama di sisi hostnya
 * (checkDeviceFeatures), jadi lapisan ini TIDAK dipasang saat Vortek aktif. Fitur palsu dibuang lagi saat vkCreateDevice
 * bila driver aslinya memang tidak punya. Matikan/ubah dengan env TINY_VK_SPOOF_FEATURES (none / all / daftar nama), mis. lewat
 * "Opsi Turnip" Shortcut.
 */
object VkFeatures {
    private const val TAG = "VkFeatures"
    private const val GUEST_DIR = "/home/tiny/.local/share/tiny/extra/vkfeatures"
    private const val NAME = "VK_LAYER_TINY_features"

    /** Lapisan hasil build CI ada di data aplikasi (disalin dari assets oleh [Rootfs.ensureVkLayer]). */
    fun available(): Boolean {
        val dir = File(TinyEnv.dataPath, "tiny/extra/vkfeatures")
        return File(dir, "libVkLayer_tiny_features.so").isFile && File(dir, "VkLayer_tiny_features.json").isFile
    }

    /** Dipakai hanya untuk driver Turnip Linux di kontainer; Vortek menggantikan ICD-nya dan sudah melaporkan fitur ini sendiri. */
    private fun wanted(turnip: Boolean, vortek: Boolean) = turnip && !vortek

    /** Variabel lingkungan guest yang mengaktifkan lapisan; null bila tidak dipakai atau tidak ada di APK ini. */
    fun envList(turnip: Boolean = Cfg.turnip, vortek: Boolean = Cfg.vortekActive): List<String>? {
        if (!wanted(turnip, vortek)) return null
        if (!available()) {
            Log.w(TAG, "lapisan features tidak ada di APK ini (CI gagal membangunnya); DXVK D3D11 bisa gagal di Adreno 610")
            return null
        }
        return listOf(
            "VK_LAYER_PATH=$GUEST_DIR",
            "VK_INSTANCE_LAYERS=$NAME",
            "VK_LOADER_LAYERS_ENABLE=$NAME",
        )
    }

    /**
     * Potongan skrip shell untuk Shortcut: menambahkan lapisan ke env yang sudah ada (memlimit, DisplayX) tanpa menimpanya
     * dan tanpa menggandakan bila env global sudah memuatnya. Null bila lapisan tidak dipakai Shortcut ini.
     */
    fun shellExports(turnip: Boolean, vortek: Boolean): String? {
        if (!wanted(turnip, vortek) || !available()) return null
        return listOf(
            "case \":\${VK_INSTANCE_LAYERS:-}:\" in",
            "  *:$NAME:*) ;;",
            "  *)",
            "    export VK_LAYER_PATH=\"\${VK_LAYER_PATH:+\$VK_LAYER_PATH:}$GUEST_DIR\"",
            "    export VK_INSTANCE_LAYERS=\"\${VK_INSTANCE_LAYERS:+\$VK_INSTANCE_LAYERS:}$NAME\"",
            "    export VK_LOADER_LAYERS_ENABLE=\"\${VK_LOADER_LAYERS_ENABLE:+\$VK_LOADER_LAYERS_ENABLE,}$NAME\"",
            "    ;;",
            "esac",
        ).joinToString("\n", postfix = "\n")
    }
}
