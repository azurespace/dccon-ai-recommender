package com.dccon.aihelper.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object PkceUtil {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun generateCodeVerifier(): String = randomValue()

    fun generateCodeChallenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    fun generateState(): String = randomValue()

    fun decodeJwtPayload(jwt: String): Map<String, String> = runCatching {
        val segments = jwt.split('.')
        if (segments.size != 3) return emptyMap()
        val payload = decodeJwtObject(segments[1]) ?: return emptyMap()
        listOf("name", "email", "sub").mapNotNull { claim ->
            val value = payload[claim] as? JsonPrimitive
            value?.takeIf { it.isString }?.let { claim to it.content }
        }.toMap()
    }.getOrDefault(emptyMap())

    internal fun decodeJwtObject(segment: String): JsonObject? =
        Json.parseToJsonElement(Base64.getUrlDecoder().decode(segment).decodeToString()) as? JsonObject

    private fun randomValue(): String =
        encoder.encodeToString(ByteArray(32).also(random::nextBytes))
}
