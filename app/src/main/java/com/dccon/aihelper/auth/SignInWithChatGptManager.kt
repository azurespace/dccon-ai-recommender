package com.dccon.aihelper.auth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import com.dccon.aihelper.model.ChatGptAuthState
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class SignInWithChatGptManager(
    private val tokenStore: ChatGptTokenStore,
    httpClient: OkHttpClient = OkHttpClient(),
) {
    private val http = httpClient.newBuilder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stateLock = Any()
    private val refreshMutex = Mutex()
    private val mutableAuthState = MutableStateFlow(tokenStore.readTokens().toAuthState())
    private var authJob: Job? = null
    private var sessionVersion = 0L

    val authState: StateFlow<ChatGptAuthState> = mutableAuthState.asStateFlow()

    fun startSignIn(activityContext: Context) {
        val job = synchronized(stateLock) {
            if (authJob != null) return
            scope.launch(start = CoroutineStart.LAZY) {
                val ownJob = coroutineContext[Job]
                try {
                    val tokens = signIn(activityContext)
                    synchronized(stateLock) {
                        if (authJob === ownJob) {
                            tokenStore.writeTokens(tokens)
                            sessionVersion++
                            mutableAuthState.value = tokens.toAuthState()
                        }
                    }
                } catch (_: TimeoutCancellationException) {
                    reportError(ownJob, "ChatGPT 로그인 시간이 초과되었습니다.")
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: AuthException) {
                    Log.w(TAG, "AuthException: ${exception.message}", exception)
                    reportError(ownJob, exception.message)
                } catch (exception: Exception) {
                    Log.e(TAG, "ChatGPT sign-in failed", exception)
                    val detail = exception.message?.take(120)?.let { " ($it)" }.orEmpty()
                    reportError(ownJob, "ChatGPT 로그인에 실패했습니다: ${exception.javaClass.simpleName}$detail")
                } finally {
                    synchronized(stateLock) {
                        if (authJob === ownJob) {
                            authJob = null
                            mutableAuthState.value = mutableAuthState.value.copy(isAuthInProgress = false)
                        }
                    }
                }
            }.also {
                authJob = it
                mutableAuthState.value = mutableAuthState.value.copy(
                    isAuthInProgress = true,
                    lastError = null,
                )
            }
        }
        job.start()
    }

    suspend fun getValidAccessToken(): String? = refreshMutex.withLock {
        val (tokens, version) = synchronized(stateLock) { tokenStore.readTokens() to sessionVersion }
        if (tokens == null || !tokens.planUsageGranted) return@withLock fallbackApiKey()
        if (tokens.expiresAtEpochSec > now() + 60) return@withLock tokens.accessToken
        val refreshToken = tokens.refreshToken ?: return@withLock fallbackApiKey()

        val refreshed = try {
            val reply = requestTokens(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("client_id", tokens.issuedClientId)
                    .add("refresh_token", refreshToken)
                    .add("resource", RESOURCE)
                    .build(),
            )
            tokens.copy(
                accessToken = reply.accessToken,
                refreshToken = reply.refreshToken?.takeIf(String::isNotBlank) ?: refreshToken,
                expiresAtEpochSec = now() + reply.expiresIn,
                planUsageGranted = reply.scope?.let(::hasPlanScope) ?: tokens.planUsageGranted,
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            return@withLock fallbackApiKey()
        }

        synchronized(stateLock) {
            if (sessionVersion != version) return@withLock fallbackApiKey()
            tokenStore.writeTokens(refreshed)
            mutableAuthState.value = refreshed.toAuthState().copy(isAuthInProgress = authJob != null)
            refreshed.accessToken.takeIf { refreshed.planUsageGranted } ?: fallbackApiKey()
        }
    }

    fun signOut() {
        synchronized(stateLock) {
            cancelInProgressAuth()
            tokenStore.clearTokens()
            sessionVersion++
            mutableAuthState.value = ChatGptAuthState()
        }
    }

    fun cancelInProgressAuth() {
        synchronized(stateLock) {
            val pending = authJob ?: return
            authJob = null
            pending.cancel()
            mutableAuthState.value = mutableAuthState.value.copy(isAuthInProgress = false)
        }
    }

    private suspend fun signIn(context: Context): ChatGptTokens {
        val previous = tokenStore.readTokens()
        val hostId = tokenStore.extAgentHostId
        val clientId = tokenStore.settings.value.customClientId.trim().ifBlank {
            previous?.issuedClientId ?: DYNAMIC_CLIENT_ID
        }
        val dynamic = clientId == DYNAMIC_CLIENT_ID
        val state = PkceUtil.generateState()
        val nonce = PkceUtil.generateState()
        val verifier = PkceUtil.generateCodeVerifier()
        val server = withContext(Dispatchers.IO) {
            LoopbackOAuthServer(expectedState = state)
        }
        server.use {
            val authorizationUrl = "$ISSUER/api/accounts/authorize".toHttpUrl().newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", server.redirectUri)
                .addQueryParameter("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct")
                .addQueryParameter("resource", RESOURCE)
                .addQueryParameter("state", state)
                .addQueryParameter("nonce", nonce)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("code_challenge", PkceUtil.generateCodeChallenge(verifier))
                .addQueryParameter("ext_agent_host_id", "urn:uuid:$hostId")
                .apply {
                    if (dynamic) addQueryParameter("agent_name_hint", "DCConAIHelper")
                }
                .build()
            withContext(Dispatchers.Main.immediate) {
                openBrowser(context, Uri.parse(authorizationUrl.toString()))
            }
            val callback = server.awaitCallback()
            if (callback.state != state) throw AuthException("ChatGPT 로그인 요청을 확인할 수 없습니다.")
            if (callback.error != null) throw AuthException("ChatGPT 로그인이 취소되었거나 거부되었습니다.")
            val code = callback.code?.takeIf(String::isNotBlank)
                ?: throw AuthException("ChatGPT 인증 코드를 받지 못했습니다.")
            val issuedClientId = if (dynamic) {
                callback.issuedClientId?.takeIf { it.isNotBlank() && it != DYNAMIC_CLIENT_ID }
                    ?: throw AuthException("ChatGPT 클라이언트 ID를 받지 못했습니다.")
            } else {
                if (callback.issuedClientId != null && callback.issuedClientId != clientId) {
                    throw AuthException("ChatGPT 클라이언트 ID가 로그인 요청과 일치하지 않습니다.")
                }
                clientId
            }

            val reply = requestTokens(
                FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("client_id", issuedClientId)
                    .add("code", code)
                    .add("code_verifier", verifier)
                    .add("redirect_uri", server.redirectUri)
                    .add("resource", RESOURCE)
                    .build(),
            )
            val idToken = reply.idToken ?: throw AuthException("ChatGPT 사용자 정보를 확인할 수 없습니다.")
            verifyIdentity(idToken, issuedClientId, nonce)
            val profile = PkceUtil.decodeJwtPayload(idToken)
            if (previous != null && previous.issuedClientId == issuedClientId && previous.idToken != null &&
                PkceUtil.decodeJwtPayload(previous.idToken)["sub"] != profile["sub"]
            ) {
                throw AuthException("이 클라이언트에 연결된 ChatGPT 계정과 일치하지 않습니다.")
            }
            return ChatGptTokens(
                accessToken = reply.accessToken,
                refreshToken = reply.refreshToken?.takeIf(String::isNotBlank),
                idToken = idToken,
                expiresAtEpochSec = now() + reply.expiresIn,
                issuedClientId = issuedClientId,
                extAgentHostId = hostId,
                displayName = profile["name"],
                email = profile["email"],
                planUsageGranted = reply.scope?.let(::hasPlanScope) == true,
            )
        }
    }

    private fun openBrowser(context: Context, uri: Uri) {
        val customTab = CustomTabsIntent.Builder().build()
        if (context !is android.app.Activity) customTab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            customTab.launchUrl(context, uri)
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                    if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: ActivityNotFoundException) {
                throw AuthException("ChatGPT 로그인을 열 수 있는 브라우저가 없습니다.")
            }
        }
    }

    private suspend fun requestTokens(body: FormBody): TokenReply {
        val request = Request.Builder().url("$ISSUER/api/accounts/oauth/token").post(body).build()
        return json.decodeFromString<TokenReply>(http.newCall(request).awaitSuccessfulBody()).also {
            require(it.accessToken.isNotBlank() && it.expiresIn in 1..(Long.MAX_VALUE - now()))
        }
    }

    private suspend fun verifyIdentity(token: String, clientId: String, nonce: String) {
        val segments = token.split('.')
        require(segments.size == 3)
        val header = requireNotNull(PkceUtil.decodeJwtObject(segments[0]))
        val kid = header.string("kid")
        require(header.string("alg") == "RS256" && !kid.isNullOrBlank())

        val request = Request.Builder().url("$ISSUER/.well-known/jwks.json").build()
        val jwks = json.parseToJsonElement(http.newCall(request).awaitSuccessfulBody()) as JsonObject
        val keys = jwks["keys"] as JsonArray
        val key = keys.filterIsInstance<JsonObject>().single { it.string("kid") == kid }
        require(key.string("kty") == "RSA")
        require(key.string("alg") in listOf(null, "RS256") && key.string("use") in listOf(null, "sig"))
        val decoder = Base64.getUrlDecoder()
        val modulus = BigInteger(1, decoder.decode(requireNotNull(key.string("n"))))
        val exponent = BigInteger(1, decoder.decode(requireNotNull(key.string("e"))))
        require(modulus.bitLength() >= 2048 && exponent >= BigInteger.valueOf(3) && exponent.testBit(0))
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(publicKey)
        verifier.update("${segments[0]}.${segments[1]}".toByteArray())
        require(verifier.verify(decoder.decode(segments[2])))

        val claims = requireNotNull(PkceUtil.decodeJwtObject(segments[1]))
        val audience = when (val value = claims["aud"]) {
            is JsonPrimitive -> listOfNotNull(value.takeIf { it.isString }?.content)
            is JsonArray -> value.filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
            else -> emptyList()
        }
        val now = now()
        require(claims.string("iss")?.trimEnd('/') == ISSUER && claims.string("nonce") == nonce)
        require(clientId in audience && (audience.size == 1 || claims.string("azp") == clientId))
        require(!claims.string("sub").isNullOrBlank())
        require((claims["exp"] as? JsonPrimitive)?.longOrNull?.let { it > now - 300 } == true)
        require((claims["iat"] as? JsonPrimitive)?.longOrNull?.let { it <= now + 300 } == true)
    }

    private fun reportError(job: Job?, message: String) {
        synchronized(stateLock) {
            if (authJob === job) mutableAuthState.value = mutableAuthState.value.copy(lastError = message)
        }
    }

    private fun fallbackApiKey(): String? =
        tokenStore.settings.value.fallbackApiKey.trim().takeIf(String::isNotEmpty)

    private fun ChatGptTokens?.toAuthState(): ChatGptAuthState = if (this == null) {
        ChatGptAuthState()
    } else {
        ChatGptAuthState(
            isSignedIn = true,
            displayName = displayName,
            email = email,
            clientId = issuedClientId,
            expiresAtEpochSec = expiresAtEpochSec,
            lastError = if (!planUsageGranted) "ChatGPT 플랜 사용 권한이 부여되지 않았습니다." else null,
        )
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private class AuthException(override val message: String) : Exception(message)

    @Serializable
    private data class TokenReply(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long,
        val scope: String? = null,
    )

    private companion object {
        const val TAG = "SignInWithChatGpt"
        const val ISSUER = "https://auth.openai.com"
        const val RESOURCE = "https://api.openai.com/v1"
        const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
        val json = Json { ignoreUnknownKeys = true }

        fun now(): Long = System.currentTimeMillis() / 1_000

        fun hasPlanScope(scope: String): Boolean {
            val granted = scope.split(' ')
            return "chatgpt.tokens.use.direct" in granted && "resource.invoke" in granted
        }
    }
}

internal suspend fun Call.awaitSuccessfulBody(): String = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    val bodyText = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        throw IOException("HTTP ${it.code}: ${bodyText.take(280)}")
                    }
                    if (bodyText.isEmpty()) throw IOException("Missing response body")
                    bodyText
                }
            })
        }
    })
}
