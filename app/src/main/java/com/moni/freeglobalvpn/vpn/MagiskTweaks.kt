package com.moni.freeglobalvpn.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Optional root-only tweaks that the Magisk module "fgv_tweaks" applies at boot
 * (see magisk/fgv_tweaks). The app never runs these without root; without root the section
 * stays disabled. Values are validated here before anything is written to disk.
 */
object MagiskTweaks {
    const val CONF_PATH = "/data/adb/fgv_tweaks.conf"
    private const val AUTO = "auto"

    data class Config(
        val displayDensity: String = AUTO,
        val fontScale: String = AUTO,
        val animationScale: String = AUTO,
    )

    private val densityRe = Regex("^[0-9]{3}$")
    private val decimalRe = Regex("^[0-9]+(\\.[0-9]{1,2})?$")

    /** Returns an error message for the first invalid value, or null if all are valid. */
    fun validate(c: Config): String? {
        if (c.displayDensity != AUTO && !(densityRe.matches(c.displayDensity) && c.displayDensity.toInt() in 160..640))
            return "Display density must be 160–640 or auto"
        if (c.fontScale != AUTO && !(decimalRe.matches(c.fontScale) && c.fontScale.toDouble() in 0.85..1.5))
            return "Font scale must be 0.85–1.5 or auto"
        if (c.animationScale != AUTO && !(decimalRe.matches(c.animationScale) && c.animationScale.toDouble() in 0.0..2.0))
            return "Animation scale must be 0–2 or auto"
        return null
    }

    /** Runs a command as root. Returns stdout on success, or null if root is not granted or it failed. */
    private suspend fun su(input: String? = null): String? = withContext(Dispatchers.IO) {
        runCatching {
            val p = ProcessBuilder("su").redirectErrorStream(true).start()
            input?.let { p.outputStream.use { o -> o.write(it.toByteArray()) } } ?: p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(10, TimeUnit.SECONDS)) { p.destroyForcibly(); return@runCatching null }
            if (p.exitValue() == 0) out else null
        }.getOrNull()
    }

    /** True when root is granted to this app. */
    suspend fun hasRoot(): Boolean = su("id -u\nexit\n")?.trim()?.lines()?.firstOrNull() == "0"

    /** True when the module's config file exists (module installed and booted once). */
    suspend fun isModuleInstalled(): Boolean =
        su("[ -f $CONF_PATH ] && echo yes || echo no\nexit\n")?.trim()?.endsWith("yes") == true

    /** Reads the current config from the device, or null if it can't be read. */
    suspend fun read(): Config? {
        val text = su("cat $CONF_PATH 2>/dev/null\nexit\n") ?: return null
        val map = text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .associate { it.substringBefore("=") to it.substringAfter("=") }
        return Config(
            displayDensity = map["DISPLAY_DENSITY"] ?: AUTO,
            fontScale = map["FONT_SCALE"] ?: AUTO,
            animationScale = map["ANIMATION_SCALE"] ?: AUTO,
        )
    }

    /**
     * Writes the config. Values are validated first, so only digits, dots and "auto" ever reach the
     * root shell. Takes effect after the next reboot (the module applies settings at boot).
     */
    suspend fun write(c: Config): Boolean {
        if (validate(c) != null) return false
        val body = buildString {
            appendLine("# Written by Free Global VPN app")
            appendLine("DISPLAY_DENSITY=${c.displayDensity}")
            appendLine("FONT_SCALE=${c.fontScale}")
            appendLine("ANIMATION_SCALE=${c.animationScale}")
        }
        // Values were validated above (digits, dot, or "auto" only), so the heredoc body is safe.
        val script = "cat > $CONF_PATH <<'FGV_EOF'\n$body" + "FGV_EOF\n" +
            "chmod 0644 $CONF_PATH\nexit\n"
        return su(script) != null
    }
}
