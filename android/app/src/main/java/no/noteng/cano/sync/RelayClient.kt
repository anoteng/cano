package no.noteng.cano.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class RelayException(val code: Int, message: String) : IOException(message)

@Serializable data class WireOp(val kind: String, val ciphertext: String)
@Serializable data class WireOpOut(val seq: Long, val kind: String, val ciphertext: String)
@Serializable data class PutTripBody(val read_hash: String, val write_hash: String, val snapshot: WireOp? = null)
@Serializable data class PutTripResult(val created: Boolean, val seq: Long? = null, val expires_at: Long)
@Serializable data class AiPageResult(val id: String, val token: String, val expires_at: Long)
@Serializable data class PostOpsBody(val ops: List<WireOp>)
@Serializable data class PostOpsResult(val seq: Long, val expires_at: Long)
@Serializable data class GetOpsResult(
    val role: String,
    val ops: List<WireOpOut>,
    val latest: Long,
    val more: Boolean,
    val expires_at: Long,
)

/** Minimal client for the relay in server/app.py. */
class RelayClient(private val baseUrl: String = RELAY_URL) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun putTrip(shareId: String, writeAuth: String, body: PutTripBody): PutTripResult =
        json.decodeFromString(PutTripResult.serializer(),
            request("PUT", "/v1/trips/$shareId", writeAuth, json.encodeToString(PutTripBody.serializer(), body)))

    suspend fun postOps(shareId: String, auth: String, ops: List<WireOp>): PostOpsResult =
        json.decodeFromString(PostOpsResult.serializer(),
            request("POST", "/v1/trips/$shareId/ops", auth, json.encodeToString(PostOpsBody.serializer(), PostOpsBody(ops))))

    suspend fun getOps(shareId: String, auth: String, after: Long): GetOpsResult =
        json.decodeFromString(GetOpsResult.serializer(), request("GET", "/v1/trips/$shareId/ops?after=$after", auth, null))

    /** Publishes plain text for an AI to read at [aiPageUrl] (readable by anyone with the link, 24 h). */
    suspend fun createAiPage(text: String): AiPageResult =
        json.decodeFromString(AiPageResult.serializer(), request("POST", "/v1/ai", null, text, "text/markdown; charset=utf-8"))

    suspend fun deleteAiPage(id: String, token: String) {
        request("DELETE", "/v1/ai/$id", token, null)
    }

    fun aiPageUrl(id: String) = "$baseUrl/ai/$id"

    suspend fun putBlob(shareId: String, auth: String, blobId: String, data: ByteArray) {
        raw("PUT", "/v1/trips/$shareId/blobs/$blobId", auth, data)
    }

    suspend fun getBlob(shareId: String, auth: String, blobId: String): ByteArray =
        raw("GET", "/v1/trips/$shareId/blobs/$blobId", auth, null)

    private suspend fun raw(method: String, path: String, auth: String, body: ByteArray?): ByteArray =
        withContext(Dispatchers.IO) {
            val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = 60_000
                conn.setRequestProperty("Authorization", "Bearer $auth")
                if (body != null) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.setRequestProperty("Content-Type", "application/octet-stream")
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val text = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    throw RelayException(code, "HTTP $code: ${text.take(200)}")
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

    private suspend fun request(
        method: String, path: String, auth: String?, body: String?,
        contentType: String = "application/json",
    ): String =
        withContext(Dispatchers.IO) {
            val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                if (auth != null) conn.setRequestProperty("Authorization", "Bearer $auth")
                conn.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", contentType)
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code !in 200..299) throw RelayException(code, "HTTP $code: ${text.take(200)}")
                text
            } finally {
                conn.disconnect()
            }
        }
}
