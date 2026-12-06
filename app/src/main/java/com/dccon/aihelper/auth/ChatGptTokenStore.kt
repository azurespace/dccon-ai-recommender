package com.dccon.aihelper.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.dccon.aihelper.model.AppSettings
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ChatGptTokens(
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String?,
    val expiresAtEpochSec: Long,
    val issuedClientId: String,
    val extAgentHostId: String,
    val displayName: String?,
    val email: String?,
    val planUsageGranted: Boolean = true,
)

class ChatGptTokenStore(context: Context) {
    private val appContext = context.applicationContext
    private val identity = appContext.getSharedPreferences("chatgpt_host", Context.MODE_PRIVATE)
    private val prefs = openPreferences(appContext)
    private val mutableSettings = MutableStateFlow(readSettings())

    val settings: StateFlow<AppSettings> = mutableSettings.asStateFlow()

    val extAgentHostId: String
        get() = synchronized(hostIdLock) {
            identity.getString("ext_agent_host_id", null) ?: UUID.randomUUID().toString().also {
                check(identity.edit().putString("ext_agent_host_id", it).commit())
            }
        }

    fun readTokens(): ChatGptTokens? {
        val values = prefs.all
        val accessToken = values["access_token"] as? String ?: return null
        val clientId = values["issued_client_id"] as? String ?: return null
        return ChatGptTokens(
            accessToken = accessToken,
            refreshToken = values["refresh_token"] as? String,
            idToken = values["id_token"] as? String,
            expiresAtEpochSec = values["expires_at"] as? Long ?: 0L,
            issuedClientId = clientId,
            extAgentHostId = extAgentHostId,
            displayName = values["display_name"] as? String,
            email = values["email"] as? String,
            planUsageGranted = values["plan_usage_granted"] as? Boolean ?: true,
        )
    }

    fun writeTokens(tokens: ChatGptTokens) {
        check(prefs.edit()
            .putString("access_token", tokens.accessToken)
            .putString("refresh_token", tokens.refreshToken)
            .putString("id_token", tokens.idToken)
            .putLong("expires_at", tokens.expiresAtEpochSec)
            .putString("issued_client_id", tokens.issuedClientId)
            .putString("display_name", tokens.displayName)
            .putString("email", tokens.email)
            .putBoolean("plan_usage_granted", tokens.planUsageGranted)
            .commit())
    }

    fun clearTokens() {
        check(prefs.edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("id_token")
            .remove("expires_at")
            .remove("issued_client_id")
            .remove("display_name")
            .remove("email")
            .remove("plan_usage_granted")
            .commit())
    }

    fun readSettings(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            modelName = prefs.getString("model_name", defaults.modelName) ?: defaults.modelName,
            reasoningEffort = prefs.getString("reasoning_effort", defaults.reasoningEffort) ?: defaults.reasoningEffort,
            serviceTier = prefs.getString("service_tier", defaults.serviceTier) ?: defaults.serviceTier,
            customClientId = prefs.getString("custom_client_id", "").orEmpty(),
            autoShowOverlayInDcInside = prefs.getBoolean(
                "auto_show_overlay", defaults.autoShowOverlayInDcInside,
            ),
            autoRecommendOnOpen = prefs.getBoolean("auto_recommend", defaults.autoRecommendOnOpen),
            backgroundPrefetchEnabled = prefs.getBoolean(
                "background_prefetch", defaults.backgroundPrefetchEnabled,
            ),
            rankReactionsLocally = prefs.getBoolean("rank_reactions_locally", defaults.rankReactionsLocally),
            preferOfflineLocalOnly = prefs.getBoolean("prefer_offline_local", defaults.preferOfflineLocalOnly),
            userPersona = prefs.getString("user_persona", defaults.userPersona) ?: defaults.userPersona,
            fallbackApiKey = prefs.getString("fallback_api_key", "").orEmpty(),
        )
    }

    @Synchronized
    fun writeSettings(settings: AppSettings) {
        prefs.edit()
            .putString("model_name", settings.modelName)
            .putString("service_tier", settings.serviceTier)
            .putString("reasoning_effort", settings.reasoningEffort)
            .putString("custom_client_id", settings.customClientId)
            .putBoolean("auto_show_overlay", settings.autoShowOverlayInDcInside)
            .putBoolean("auto_recommend", settings.autoRecommendOnOpen)
            .putBoolean("background_prefetch", settings.backgroundPrefetchEnabled)
            .putBoolean("rank_reactions_locally", settings.rankReactionsLocally)
            .putBoolean("prefer_offline_local", settings.preferOfflineLocalOnly)
            .putString("user_persona", settings.userPersona)
            .putString("fallback_api_key", settings.fallbackApiKey)
            .apply()
        mutableSettings.value = settings
    }

    @Synchronized
    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        writeSettings(transform(settings.value))
    }

    private companion object {
        val hostIdLock = Any()

        fun openPreferences(context: Context): SharedPreferences = try {
            val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                context,
                "chatgpt_secure",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) {
            context.getSharedPreferences("chatgpt_private", Context.MODE_PRIVATE)
        }
    }
}
