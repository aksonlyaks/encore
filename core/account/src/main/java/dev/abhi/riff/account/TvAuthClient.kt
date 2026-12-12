package dev.abhi.riff.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * "Sign in like a TV": the OAuth 2.0 device flow that the YouTube TV app uses, ported from
 * SmartTube (MediaServiceCore, MIT). Riff never sees your password. You approve a short code at
 * yt.be/activate on any device where you're signed in to Google.
 *
 * The client ID and secret are not hard-coded. They're pulled from the YouTube TV web app's base
 * JavaScript, so Riff keeps working when YouTube rotates them.
 */
class TvAuthClient(private val http: OkHttpClient) {

    data class ClientCredentials(val clientId: String, val clientSecret: String)
    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUrl: String,
        val expiresInSec: Int,
        val intervalSec: Int,
    )
    data class Tokens(val accessToken: String, val refreshToken: String?, val expiresInSec: Int, val tokenType: String)
    data class AccountInfo(val name: String, val handle: String?, val photoUrl: String?, val isSelected: Boolean)

    sealed class PollResult {
        data class Approved(val tokens: Tokens) : PollResult()
        data object Pending : PollResult()
        data object SlowDown : PollResult()
        data class Failed(val reason: String) : PollResult()
    }

    @Volatile private var credentials: ClientCredentials? = null

    suspend fun credentials(): ClientCredentials = credentials ?: withContext(Dispatchers.IO) {
        val tvPage = get("https://www.youtube.com/tv", tvHeaders())
        val baseJsPath = BASE_JS_PATTERNS.firstNotNullOfOrNull { it.find(tvPage)?.groupValues?.get(1) }
            ?: throw IOException("Couldn't find the YouTube TV base script")
        val baseJsUrl = if (baseJsPath.startsWith("http")) baseJsPath else "https://www.youtube.com$baseJsPath"
        val js = get(baseJsUrl, tvHeaders())
        val match = CLIENT_PATTERN.find(js) ?: throw IOException("Couldn't find the TV OAuth client in base.js")
        ClientCredentials(match.groupValues[1], match.groupValues[2]).also { credentials = it }
    }

    suspend fun requestDeviceCode(deviceId: String): DeviceCode = withContext(Dispatchers.IO) {
        val c = credentials()
        val body = JSONObject()
            .put("client_id", c.clientId)
            .put("device_id", deviceId)
            .put("model_name", MODEL_NAME)
            .put("scope", SCOPE)
        val json = postJson("https://www.youtube.com/o/oauth2/device/code", body, tvHeaders())
        DeviceCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUrl = json.optString("verification_url", "https://yt.be/activate"),
            expiresInSec = json.optInt("expires_in", 1800),
            intervalSec = json.optInt("interval", 5),
        )
    }

    suspend fun pollForTokens(deviceCode: String): PollResult = withContext(Dispatchers.IO) {
        val c = credentials()
        val body = JSONObject()
            .put("code", deviceCode)
            .put("client_id", c.clientId)
            .put("client_secret", c.clientSecret)
            .put("grant_type", DEVICE_GRANT)
        val json = postJson("https://www.youtube.com/o/oauth2/token", body, tvHeaders(), allowErrors = true)
        when (val error = json.optString("error")) {
            "" -> PollResult.Approved(json.toTokens())
            "authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown
            "access_denied" -> PollResult.Failed("Sign-in was declined")
            "expired_token" -> PollResult.Failed("The code expired, try again")
            else -> PollResult.Failed(json.optString("error_description", error))
        }
    }

    suspend fun refresh(refreshToken: String): Tokens = withContext(Dispatchers.IO) {
        val c = credentials()
        val body = JSONObject()
            .put("refresh_token", refreshToken)
            .put("client_id", c.clientId)
            .put("client_secret", c.clientSecret)
            .put("grant_type", "refresh_token")
        postJson("https://www.youtube.com/o/oauth2/token", body, tvHeaders()).toTokens()
    }

    /** Name, handle and avatar of the signed-in account (and its brand accounts). */
    suspend fun accounts(authorization: String): List<AccountInfo> = withContext(Dispatchers.IO) {
        val body = tvContext().put(
            "accountReadMask",
            JSONObject().put("returnOwner", true).put("returnBrandAccounts", true).put("returnPersonaAccounts", false),
        )
        val json = postJson(
            "https://www.youtube.com/youtubei/v1/account/accounts_list?prettyPrint=false",
            body,
            tvHeaders() + ("Authorization" to authorization),
        )
        val items = json.optJSONArray("contents")?.optJSONObject(0)
            ?.optJSONObject("accountSectionListRenderer")?.optJSONArray("contents")?.optJSONObject(0)
            ?.optJSONObject("accountItemSectionRenderer")?.optJSONArray("contents")
            ?: return@withContext emptyList()
        (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i)?.optJSONObject("accountItem") ?: return@mapNotNull null
            AccountInfo(
                name = Json.text(item.optJSONObject("accountName")) ?: "Google account",
                handle = Json.text(item.optJSONObject("channelHandle")),
                photoUrl = item.optJSONObject("accountPhoto")?.optJSONArray("thumbnails")?.let { t ->
                    t.optJSONObject(t.length() - 1)?.optString("url")
                }?.let { if (it.startsWith("//")) "https:$it" else it },
                isSelected = item.optBoolean("isSelected"),
            )
        }
    }

    // ---------- HTTP helpers ----------

    private fun get(url: String, headers: Map<String, String>): String {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            return r.body.string()
        }
    }

    private fun postJson(
        url: String,
        body: JSONObject,
        headers: Map<String, String>,
        allowErrors: Boolean = false,
    ): JSONObject {
        val request = Request.Builder().url(url)
            .post(body.toString().toRequestBody(JSON))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(request).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful && !allowErrors) throw IOException("HTTP ${r.code}: ${text.take(200)}")
            return runCatching { JSONObject(text) }.getOrElse { throw IOException("Unexpected response (HTTP ${r.code})") }
        }
    }

    private fun JSONObject.toTokens() = Tokens(
        accessToken = getString("access_token"),
        refreshToken = optString("refresh_token").ifBlank { null },
        expiresInSec = optInt("expires_in", 3600),
        tokenType = optString("token_type", "Bearer"),
    )

    companion object {
        const val TV_CLIENT_NAME = "TVHTML5"
        const val TV_CLIENT_VERSION = "7.20260901.15.00"
        const val TV_USER_AGENT =
            "Mozilla/5.0 (Linux armeabi-v7a; Android 7.1.2; Fire OS 6.0) Cobalt/22.lts.3.306369-gold " +
                "(unlike Gecko) v8/8.8.278.8-jit gles Starboard/13, Amazon_ATV_mediatek8695_2019/NS6294 " +
                "(Amazon, AFTMM, Wireless) com.amazon.firetv.youtube/22.3.r2.v66"

        private const val SCOPE = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"
        private const val DEVICE_GRANT = "http://oauth.net/grant_type/device/1.0"
        private const val MODEL_NAME = "ytlr::"
        private val JSON = "application/json".toMediaType()

        private val BASE_JS_PATTERNS = listOf(
            Regex("id=\"base-js\" src=\"(.*?)\""),
            Regex("\\.src = '(.*?m=base)'"),
            Regex("\\.src = '(.*?)'; .\\.id = 'base-js'"),
        )
        private val CLIENT_PATTERN =
            Regex("clientId:\"([-\\w]+\\.apps\\.googleusercontent\\.com)\",\\n?[$\\w]+:\"(\\w+)\"")

        fun tvHeaders(): Map<String, String> = mapOf(
            "User-Agent" to TV_USER_AGENT,
            "Referer" to "https://www.youtube.com/tv",
            "Origin" to "https://www.youtube.com",
        )

        fun tvContext(): JSONObject = JSONObject().put(
            "context",
            JSONObject().put(
                "client",
                JSONObject()
                    .put("clientName", TV_CLIENT_NAME)
                    .put("clientVersion", TV_CLIENT_VERSION)
                    .put("hl", "en")
                    .put("gl", "IN"),
            ),
        )
    }
}

internal object Json {
    /** InnerTube text is either {"simpleText": "..."} or {"runs": [{"text": "..."}, ...]}. */
    fun text(obj: JSONObject?): String? {
        if (obj == null) return null
        obj.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = obj.optJSONArray("runs") ?: return null
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
            .ifBlank { null }
    }
}
