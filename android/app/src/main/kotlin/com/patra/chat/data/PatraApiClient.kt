package com.patra.chat.data

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class PatraApiException(message: String) : Exception(message)

class PatraApiClient(
    private val baseUrlProvider: () -> String,
    private val tokenProvider: () -> String?,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(45, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun register(
        phone: String,
        username: String,
        displayName: String,
        password: String,
    ): AuthResponse {
        val body = json.encodeToString(RegisterRequest(phone, username, displayName, password))
        return postJson("/api/auth/register", body, authenticated = false)
    }

    suspend fun login(identifier: String, password: String): AuthResponse {
        val body = json.encodeToString(LoginRequest(identifier, password))
        return postJson("/api/auth/login", body, authenticated = false)
    }

    suspend fun getMe(): UserResponse = getJson("/api/auth/me")

    suspend fun updateProfile(
        displayName: String? = null,
        about: String? = null,
        avatarUrl: String? = null,
        fcmToken: String? = null,
    ): UserResponse {
        val body = json.encodeToString(UpdateProfileRequest(displayName, about, avatarUrl, fcmToken))
        return patchJson("/api/auth/me", body)
    }

    suspend fun getIceServers(): IceServersResponse = getJson("/api/calls/ice-servers")

    suspend fun searchUsers(query: String): UsersResponse {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return getJson("/api/users?search=$encoded")
    }

    suspend fun syncContacts(phones: List<String>): SyncContactsResponse {
        val body = json.encodeToString(SyncContactsRequest(phones))
        return postJson("/api/users/sync-contacts", body, authenticated = true)
    }

    suspend fun getChats(): ChatsResponse = getJson("/api/chats")

    suspend fun createOrGetChat(recipientId: String): CreateChatResponse {
        val body = json.encodeToString(CreateChatRequest(recipientId))
        return postJson("/api/chats", body, authenticated = true)
    }

    suspend fun getMessages(chatId: String, limit: Int = 50): MessagesResponse =
        getJson("/api/chats/$chatId/messages?limit=$limit")

    suspend fun sendMessageRest(chatId: String, payload: SendMessageRequest): SendMessageResponse {
        val body = json.encodeToString(payload)
        return postJson("/api/chats/$chatId/messages", body, authenticated = true)
    }

    suspend fun deleteChat(chatId: String): DeleteChatResponse =
        deleteJson("/api/chats/$chatId")

    suspend fun uploadMedia(
        bytes: ByteArray,
        filename: String,
        mimeType: String,
    ): MediaUploadResponse = withContext(Dispatchers.IO) {
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                filename,
                bytes.toRequestBody(mimeType.toMediaType()),
            )
            .build()

        val request = buildRequest("/api/media/upload", authenticated = true)
            .post(multipartBody)
            .build()

        execute(request)
    }

    private suspend inline fun <reified T> getJson(path: String): T =
        withContext(Dispatchers.IO) {
            val request = buildRequest(path, authenticated = true).get().build()
            execute(request)
        }

    private suspend inline fun <reified T> deleteJson(path: String): T =
        withContext(Dispatchers.IO) {
            val request = buildRequest(path, authenticated = true).delete().build()
            execute(request)
        }

    private suspend inline fun <reified T> postJson(
        path: String,
        bodyJson: String,
        authenticated: Boolean,
    ): T = withContext(Dispatchers.IO) {
        val request = buildRequest(path, authenticated)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .build()
        execute(request)
    }

    private suspend inline fun <reified T> patchJson(
        path: String,
        bodyJson: String,
    ): T = withContext(Dispatchers.IO) {
        val request = buildRequest(path, authenticated = true)
            .patch(bodyJson.toRequestBody(jsonMediaType))
            .build()
        execute(request)
    }

    private fun buildRequest(path: String, authenticated: Boolean): Request.Builder {
        val builder = Request.Builder()
            .url("${baseUrlProvider()}$path")
            .header("Accept", "application/json")

        if (authenticated) {
            val token = tokenProvider()
                ?: throw PatraApiException("Session expired. Please log in again.")
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    private inline fun <reified T> execute(request: Request): T {
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw PatraApiException("Network error: ${e.message ?: "Unable to reach server"}")
        }

        response.use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val parsedError = runCatching {
                    json.decodeFromString<ErrorResponse>(raw).error
                }.getOrNull()
                throw PatraApiException(parsedError ?: "Server error (${res.code})")
            }
            return json.decodeFromString(raw)
        }
    }
}
