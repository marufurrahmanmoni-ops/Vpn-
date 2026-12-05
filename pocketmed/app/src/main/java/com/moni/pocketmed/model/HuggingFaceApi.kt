package com.moni.pocketmed.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** Minimal Hugging Face Hub client: file metadata (for the SHA-256 of LFS files) and token checks. */
class HuggingFaceApi(private val client: OkHttpClient, private val base: String = "https://huggingface.co") {

    data class RemoteFile(val path: String, val size: Long, val sha256: String?)

    fun listFiles(repo: String, token: String?, revision: String = "main"): List<RemoteFile> {
        val req = Request.Builder().url("$base/api/models/$repo/tree/$revision").apply {
            if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
        }.build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) throw GatedModelException(resp.code)
            if (!resp.isSuccessful) throw HttpStatusException(resp.code)
            return parseTree(resp.body.string())
        }
    }

    /** Returns the Hub user name for a token, or throws on an invalid token. */
    fun whoAmI(token: String): String {
        val req = Request.Builder().url("$base/api/whoami-v2").header("Authorization", "Bearer $token").build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 401) throw GatedModelException(401)
            if (!resp.isSuccessful) throw HttpStatusException(resp.code)
            val o = Json.parseToJsonElement(resp.body.string()).jsonObject
            return o["name"]?.jsonPrimitive?.content ?: "unknown"
        }
    }

    companion object {
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        fun parseTree(json: String): List<RemoteFile> =
            (Json.parseToJsonElement(json) as JsonArray).map { el ->
                val o = el.jsonObject
                val lfs = o["lfs"]?.jsonObject
                val sha = lfs?.get("oid")?.jsonPrimitive?.content?.takeIf { HEX64.matches(it) }
                RemoteFile(
                    path = o["path"]!!.jsonPrimitive.content,
                    size = o["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: -1,
                    sha256 = sha,
                )
            }
    }
}
