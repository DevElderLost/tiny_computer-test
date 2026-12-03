package com.example.tiny_computer.core

import android.util.Log
import java.io.File

/**
 * Batas memori Vulkan untuk aplikasi di dalam kontainer (Pengaturan > Batas memori). Dijalankan oleh lapisan Vulkan
 * VK_LAYER_TINY_memlimit (extra/vkmemlimit): memotong ukuran heap yang dilaporkan dan menolak alokasi di atas batas.
 * Batas untuk compositor sendiri ada di sisi native (vk_membudget.c) dan tidak lewat sini.
 */
object VkMemLimit {
    private const val TAG = "VkMemLimit"
    private const val GUEST_DIR = "/home/tiny/.local/share/tiny/extra/vkmemlimit"
    private const val NAME = "VK_LAYER_TINY_memlimit"

    /** Pilihan batas (MiB); 0 = tanpa batas. */
    val STEPS = listOf(0, 512, 1024, 2048, 3072, 4096, 6144, 8192, 12288, 16384)

    /** Lapisan hasil build CI ada di data aplikasi (disalin dari assets oleh [Rootfs.ensureVkLayer]). */
    fun available(): Boolean {
        val dir = File(TinyEnv.dataPath, "tiny/extra/vkmemlimit")
        return File(dir, "libVkLayer_tiny_memlimit.so").isFile && File(dir, "VkLayer_tiny_memlimit.json").isFile
    }

    /**
     * Variabel lingkungan guest yang mengaktifkan lapisan dengan batas [mb] MiB; null bila tanpa batas.
     *
     * Null juga saat [vortek] aktif: Vortek sudah membatasi heap dan alokasi sendiri di host (Options.maxDeviceMemory, lihat
     * [com.example.tiny_computer.vortek.VortekRenderer]; batas dari Pengaturan > Batas memori diteruskan ke sana). Lapisan guest
     * di depan ICD Vortek menghitung alokasi per handle dan mengubah heap/budget untuk kedua kalinya, dan menambah satu lapisan
     * loader di atas ICD yang tidak standar, jadi tidak dipasang.
     */
    fun envList(mb: Int = Cfg.vulkanMemMb, vortek: Boolean = Cfg.vortekActive): List<String>? {
        if (mb <= 0 || vortek) return null
        if (!available()) {
            Log.w(TAG, "batas memori Vulkan $mb MB diminta, tetapi lapisan tidak ada di APK ini (CI gagal membangunnya)")
            return null
        }
        return listOf(
            "TINY_VK_MEM_LIMIT_MB=$mb",
            "VK_LAYER_PATH=$GUEST_DIR",
            "VK_INSTANCE_LAYERS=VK_LAYER_TINY_memlimit",
            "VK_LOADER_LAYERS_ENABLE=VK_LAYER_TINY_memlimit",
        )
    }

    /**
     * Potongan skrip shell yang membuang VK_LAYER_TINY_memlimit dari VK_INSTANCE_LAYERS / VK_LOADER_LAYERS_ENABLE yang diwarisi
     * dari env sesi. Dipakai Shortcut yang memilih Vortek sendiri sementara env sesi (pengaturan global tanpa Vortek) sudah
     * memuat lapisan itu. Lapisan lain (DisplayX, features) tetap ada; variabel yang jadi kosong di-unset.
     */
    fun shellStrip(): String = listOf(
        "_tiny_strip_layer() { printf %s \"\$1\" | tr \"\$2\" '\\n' | grep -vx \"$NAME\" | paste -sd\"\$2\" - ; }",
        "case \",\${VK_INSTANCE_LAYERS:-}:\" in *$NAME*)",
        "  VK_INSTANCE_LAYERS=\"\$(_tiny_strip_layer \"\$VK_INSTANCE_LAYERS\" ':')\"",
        "  VK_LOADER_LAYERS_ENABLE=\"\$(_tiny_strip_layer \"\${VK_LOADER_LAYERS_ENABLE:-}\" ',')\"",
        "  [ -n \"\$VK_INSTANCE_LAYERS\" ] && export VK_INSTANCE_LAYERS || unset VK_INSTANCE_LAYERS",
        "  [ -n \"\$VK_LOADER_LAYERS_ENABLE\" ] && export VK_LOADER_LAYERS_ENABLE || unset VK_LOADER_LAYERS_ENABLE",
        "  unset TINY_VK_MEM_LIMIT_MB",
        "  ;;",
        "esac",
        "unset -f _tiny_strip_layer",
    ).joinToString("\n", postfix = "\n")

    /** Sama dengan [envList] sebagai potongan `A=1 B=2 ` untuk dilekatkan ke opsi lingkungan proot. */
    fun envOpt(): String? = envList()?.joinToString(" ")
}
