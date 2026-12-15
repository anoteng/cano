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

    private suspend fun request(method: String, path: String, auth: String, body: String?): String =
        withContext(Dispatchers.IO) {
            val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("Authorization", "Bearer $auth")
                conn.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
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
