package com.example.tiny_computer.core

/** Variabel lingkungan per container, diport dari Winlator (Container.DEFAULT_ENV_VARS, core/EnvVars). */
object BionicEnv {
    const val DEFAULT = "WRAPPER_MAX_IMAGE_COUNT=0 ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true WINEESYNC=1 TU_DEBUG=noconform,sysmem DXVK_HUD=devinfo,fps,frametimes,gpuload,version,api VKD3D_SHADER_MODEL=6_6"

    fun parse(text: String): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        for (part in text.trim().split(Regex("\\s+"))) {
            val i = part.indexOf('=')
            if (i > 0) map[part.substring(0, i)] = part.substring(i + 1)
        }
        return map
    }

    fun join(map: Map<String, String>): String = map.entries.joinToString(" ") { "${it.key}=${it.value}" }
}
