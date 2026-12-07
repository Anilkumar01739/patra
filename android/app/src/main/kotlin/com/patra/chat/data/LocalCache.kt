package com.patra.chat.data

import android.content.Context
import android.content.SharedPreferences
import com.patra.chat.BuildConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class LocalCache(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("patra_cache", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun getBaseUrl(): String =
        prefs.getString(KEY_BASE_URL, BuildConfig.PATRA_BASE_URL)
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.PATRA_BASE_URL

    fun saveBaseUrl(url: String) {
        prefs.edit().putString(KEY_BASE_URL, url.trim().trimEnd('/')).apply()
    }

    fun getToken(): String? = prefs.getString(KEY_TOKEN, null)

    fun saveSession(token: String, user: UserDto) {
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_USER, json.encodeToString(user))
            .apply()
    }

    fun getUser(): UserDto? {
        val raw = prefs.getString(KEY_USER, null) ?: return null
        return runCatching { json.decodeFromString<UserDto>(raw) }.getOrNull()
    }

    fun updateUser(user: UserDto) {
        prefs.edit().putString(KEY_USER, json.encodeToString(user)).apply()
    }

    fun saveChats(chats: List<ChatSummaryDto>) {
        prefs.edit().putString(KEY_CHATS, json.encodeToString(chats)).apply()
    }

    fun getChats(): List<ChatSummaryDto> {
        val raw = prefs.getString(KEY_CHATS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ChatSummaryDto>>(raw) }
            .getOrDefault(emptyList())
    }

    fun saveMessages(chatId: String, messages: List<MessageDto>) {
        prefs.edit()
            .putString("$KEY_MESSAGES_PREFIX$chatId", json.encodeToString(messages.takeLast(200)))
            .apply()
    }

    fun getMessages(chatId: String): List<MessageDto> {
        val raw = prefs.getString("$KEY_MESSAGES_PREFIX$chatId", null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<MessageDto>>(raw) }
            .getOrDefault(emptyList())
    }

    fun clearSession() {
        val savedBaseUrl = getBaseUrl()
        prefs.edit().clear().putString(KEY_BASE_URL, savedBaseUrl).apply()
    }

    private companion object {
        const val KEY_BASE_URL = "base_url"
        const val KEY_TOKEN = "token"
        const val KEY_USER = "user"
        const val KEY_CHATS = "chats"
        const val KEY_MESSAGES_PREFIX = "messages_"
    }
}
