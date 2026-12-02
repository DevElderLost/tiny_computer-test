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

    /** Ekstensi WSI Mesa yang disembunyikan saat sakelar [Cfg.vkWsiExt] mati (env TINY_VK_HIDE_EXTENSIONS milik lapisan). */
    private const val WSI_EXTENSIONS = "VK_KHR_present_id,VK_KHR_present_wait,VK_EXT_swapchain_maintenance1,VK_EXT_hdr_metadata"

    /** Lapisan hasil build CI ada di data aplikasi (disalin dari assets oleh [Rootfs.ensureVkLayer]). */
    fun available(): Boolean {
        val dir = File(TinyEnv.dataPath, "tiny/extra/vkfeatures")
        return File(dir, "libVkLayer_tiny_features.so").isFile && File(dir, "VkLayer_tiny_features.json").isFile
    }

    /** Dipakai hanya untuk driver Turnip Linux di kontainer; Vortek menggantikan ICD-nya dan sudah melaporkan fitur ini sendiri. */
    private fun wanted(turnip: Boolean, vortek: Boolean) = turnip && !vortek

    /**
     * Variabel lingkungan guest yang mengaktifkan lapisan; null bila tidak dipakai atau tidak ada di APK ini. [wsi] = ekstensi WSI
     * Vulkan menyala (bawaan); bila mati, lapisan menyembunyikannya dari aplikasi.
     */
    fun envList(turnip: Boolean = Cfg.turnip, vortek: Boolean = Cfg.vortekActive, wsi: Boolean = Cfg.vkWsiExt): List<String>? {
        if (!wanted(turnip, vortek)) return null
        if (!available()) {
            Log.w(TAG, "lapisan features tidak ada di APK ini (CI gagal membangunnya); DXVK D3D11 bisa gagal di Adreno 610")
            return null
        }
        return listOfNotNull(
            "VK_LAYER_PATH=$GUEST_DIR",
            "VK_INSTANCE_LAYERS=$NAME",
            "VK_LOADER_LAYERS_ENABLE=$NAME",
            if (wsi) null else "TINY_VK_HIDE_EXTENSIONS=$WSI_EXTENSIONS",
        )
    }

    /**
     * Potongan skrip shell untuk Shortcut: menambahkan lapisan ke env yang sudah ada (memlimit, DisplayX) tanpa menimpanya
     * dan tanpa menggandakan bila env global sudah memuatnya. Null bila lapisan tidak dipakai Shortcut ini.
     */
    fun shellExports(turnip: Boolean, vortek: Boolean, wsi: Boolean = Cfg.vkWsiExt): String? {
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
            // sakelar ekstensi WSI: mati = sembunyikan; menyala = cabut hanya bila nilainya masih milik sakelar ini (env sesi lama),
            // supaya TINY_VK_HIDE_EXTENSIONS buatan sendiri di opsi Shortcut tidak ikut terhapus
            if (wsi) "if [ \"\${TINY_VK_HIDE_EXTENSIONS:-}\" = \"$WSI_EXTENSIONS\" ]; then unset TINY_VK_HIDE_EXTENSIONS; fi"
            else "export TINY_VK_HIDE_EXTENSIONS=\"$WSI_EXTENSIONS\"",
        ).joinToString("\n", postfix = "\n")
    }
}
