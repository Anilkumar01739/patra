package com.patra.chat

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object AuthRoute : NavKey

@Serializable
data object ChatsRoute : NavKey

@Serializable
data object NewChatRoute : NavKey

@Serializable
data class ChatRoomRoute(
    val chatId: String,
    val otherUserId: String,
    val otherPhone: String,
    val otherUsername: String,
    val otherDisplayName: String,
    val otherAbout: String,
    val otherIsOnline: Boolean,
    val otherLastSeenAt: String,
) : NavKey

@Serializable
data object ProfileRoute : NavKey
