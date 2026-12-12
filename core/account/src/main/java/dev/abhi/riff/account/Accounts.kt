package dev.abhi.riff.account

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class Account(
    val id: String,
    val refreshToken: String,
    val name: String,
    val handle: String?,
    val photoUrl: String?,
)

data class AccountsState(
    val accounts: List<Account> = emptyList(),
    val selectedId: String? = null,
) {
    val selected: Account? get() = accounts.firstOrNull { it.id == selectedId }
}

/** Progress of the "enter this code at yt.be/activate" flow, for the sign-in screen. */
sealed interface SignInStep {
    data object Preparing : SignInStep
    data class ShowCode(val userCode: String, val verificationUrl: String, val expiresAtMs: Long) : SignInStep
    data class Done(val account: Account) : SignInStep
    data class Error(val message: String) : SignInStep
}

/**
 * Multiple Google accounts, one selected. Only refresh tokens are stored (encrypted); access
 * tokens live in memory and are refreshed a few minutes before they expire, like SmartTube does.
 */
@SuppressLint("StaticFieldLeak")
object Accounts {
    private lateinit var store: SecureStore
    private lateinit var prefs: android.content.SharedPreferences
    lateinit var tv: TvAuthClient
        private set
    val http: OkHttpClient = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    private val _state = MutableStateFlow(AccountsState())
    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private val tokenLock = Mutex()
    private var cachedHeader: Pair<String, Long>? = null // header to expiry time
    private var cachedFor: String? = null

    fun init(context: Context) {
        if (::store.isInitialized) return
        store = SecureStore(context.applicationContext, "accounts")
        prefs = context.applicationContext.getSharedPreferences("account_meta", Context.MODE_PRIVATE)
        tv = TvAuthClient(http)
        _state.value = load()
    }

    val isSignedIn: Boolean get() = _state.value.selected != null

    /** A device ID that stays stable for this install, as the TV flow expects. */
    private val deviceId: String
        get() = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }

    /** Runs the whole device flow, reporting each step. Cancel the coroutine to abort. */
    suspend fun signIn(onStep: (SignInStep) -> Unit) {
        onStep(SignInStep.Preparing)
        try {
            val code = tv.requestDeviceCode(deviceId)
            val expiresAt = System.currentTimeMillis() + code.expiresInSec * 1000L
            onStep(SignInStep.ShowCode(code.userCode, code.verificationUrl, expiresAt))
            var interval = code.intervalSec.coerceAtLeast(2) * 1000L
            while (System.currentTimeMillis() < expiresAt) {
                delay(interval)
                when (val r = tv.pollForTokens(code.deviceCode)) {
                    TvAuthClient.PollResult.Pending -> Unit
                    TvAuthClient.PollResult.SlowDown -> interval += 2000
                    is TvAuthClient.PollResult.Failed -> { onStep(SignInStep.Error(r.reason)); return }
                    is TvAuthClient.PollResult.Approved -> {
                        val refresh = r.tokens.refreshToken
                            ?: run { onStep(SignInStep.Error("Google didn't return a refresh token")); return }
                        val header = "${r.tokens.tokenType} ${r.tokens.accessToken}"
                        val info = runCatching { tv.accounts(header) }.getOrDefault(emptyList())
                            .let { list -> list.firstOrNull { it.isSelected } ?: list.firstOrNull() }
                        val account = Account(
                            id = UUID.randomUUID().toString(),
                            refreshToken = refresh,
                            name = info?.name ?: "Google account",
                            handle = info?.handle,
                            photoUrl = info?.photoUrl,
                        )
                        addAndSelect(account, header, r.tokens.expiresInSec)
                        onStep(SignInStep.Done(account))
                        return
                    }
                }
            }
            onStep(SignInStep.Error("The code expired, try again"))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onStep(SignInStep.Error(e.message ?: e.javaClass.simpleName))
        }
    }

    /** `Authorization` header for the selected account, or null when signed out. */
    suspend fun authorizationHeader(): String? = tokenLock.withLock {
        val account = _state.value.selected ?: return null
        val cached = cachedHeader
        if (cached != null && cachedFor == account.id && System.currentTimeMillis() < cached.second) {
            return cached.first
        }
        val tokens = tv.refresh(account.refreshToken)
        val header = "${tokens.tokenType} ${tokens.accessToken}"
        cachedHeader = header to expiryOf(tokens.expiresInSec)
        cachedFor = account.id
        header
    }

    fun select(id: String) {
        _state.update { it.copy(selectedId = id) }
        cachedHeader = null
        save()
    }

    fun remove(id: String) {
        _state.update { s ->
            val rest = s.accounts.filterNot { it.id == id }
            AccountsState(rest, if (s.selectedId == id) rest.firstOrNull()?.id else s.selectedId)
        }
        cachedHeader = null
        save()
    }

    private fun addAndSelect(account: Account, header: String, expiresInSec: Int) {
        _state.update { s ->
            // Signing in to the same Google account again replaces the old entry.
            val rest = s.accounts.filterNot { it.name == account.name && it.handle == account.handle }
            AccountsState(rest + account, account.id)
        }
        cachedHeader = header to expiryOf(expiresInSec)
        cachedFor = account.id
        save()
    }

    private fun expiryOf(expiresInSec: Int) = System.currentTimeMillis() + (expiresInSec - 300).coerceAtLeast(60) * 1000L

    private fun save() {
        val s = _state.value
        val arr = JSONArray()
        s.accounts.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("refresh", it.refreshToken).put("name", it.name)
                    .put("handle", it.handle ?: "").put("photo", it.photoUrl ?: ""),
            )
        }
        store.write(JSONObject().put("accounts", arr).put("selected", s.selectedId ?: "").toString())
    }

    private fun load(): AccountsState = runCatching {
        val json = JSONObject(store.read() ?: return AccountsState())
        val arr = json.getJSONArray("accounts")
        val accounts = (0 until arr.length()).map { i ->
            arr.getJSONObject(i).run {
                Account(
                    id = getString("id"),
                    refreshToken = getString("refresh"),
                    name = optString("name"),
                    handle = optString("handle").ifBlank { null },
                    photoUrl = optString("photo").ifBlank { null },
                )
            }
        }
        AccountsState(accounts, json.optString("selected").ifBlank { accounts.firstOrNull()?.id })
    }.getOrDefault(AccountsState())
}
