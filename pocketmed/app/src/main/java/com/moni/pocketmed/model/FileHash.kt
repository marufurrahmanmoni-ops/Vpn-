package com.moni.pocketmed.model

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.MessageDigest

object FileHash {
    suspend fun sha256(file: File, onProgress: (Long, Long) -> Unit = { _, _ -> }): String {
        val md = MessageDigest.getInstance("SHA-256")
        val total = file.length()
        file.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            var done = 0L
            var tick = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                done += n
                if (++tick % 64 == 0) onProgress(done, total)
            }
        }
        onProgress(total, total)
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
