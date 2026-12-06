package com.dccon.aihelper.auth

import java.net.Proxy
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PkceAndOAuthTest {
    @Test
    fun matchesRfc7636S256Example() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PkceUtil.generateCodeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        val verifier = PkceUtil.generateCodeVerifier()
        assertTrue(verifier.matches(Regex("[A-Za-z0-9_-]{43,128}")))
        assertNotEquals(verifier, PkceUtil.generateCodeVerifier())
        assertNotEquals(PkceUtil.generateState(), PkceUtil.generateState())
    }

    @Test
    fun decodesOnlyTextProfileClaimsAndHandlesMalformedTokens() {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
            """{"name":"홍길동","email":"user@example.com","sub":"abc","exp":123}""".toByteArray(),
        )
        assertEquals(
            mapOf("name" to "홍길동", "email" to "user@example.com", "sub" to "abc"),
            PkceUtil.decodeJwtPayload("e30.$payload.signature"),
        )
        assertTrue(PkceUtil.decodeJwtPayload("e30.*.signature").isEmpty())
        assertTrue(PkceUtil.decodeJwtPayload("bad-token").isEmpty())
    }

    @Test
    fun handlesRealLoopbackCallback() = runBlocking {
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        LoopbackOAuthServer(timeoutMillis = 5_000, expectedState = "valid").use { server ->
            val callback = async { server.awaitCallback() }
            val request = Request.Builder()
                .url("${server.redirectUri}?code=one%2Btwo&state=valid&client_id=oaiapp_test")
                .build()
            val wrongState = request.newBuilder()
                .url("${server.redirectUri}?state=invalid&code=ignored")
                .build()
            http.newCall(wrongState).awaitRejectedState()
            val page = http.newCall(request).awaitSuccessfulBody()
            assertTrue(page.contains("ChatGPT 로그인이 완료되었습니다."))
            assertTrue(page.contains("dcconaihelper://oauth/callback"))
            assertEquals(OAuthCallbackResult("one+two", "valid", "oaiapp_test", null, null), callback.await())
        }
    }

    private suspend fun okhttp3.Call.awaitRejectedState() {
        val failure = runCatching { awaitSuccessfulBody() }.exceptionOrNull()
        assertTrue(failure?.message?.startsWith("HTTP 400") == true)
    }
}
