package com.patra.chat.data

import kotlinx.serialization.Serializable

@Serializable
data class UserDto(
    val id: String,
    val phone: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val about: String = "Hey there! I am using Patra.",
    val lastSeenAt: String = "",
    val isOnline: Boolean? = null,
)

@Serializable
data class AuthResponse(
    val token: String,
    val user: UserDto,
)

@Serializable
data class UserResponse(
    val user: UserDto,
)

@Serializable
data class UsersResponse(
    val users: List<UserDto>,
)

@Serializable
data class SyncContactsResponse(
    val contacts: List<UserDto>,
)

@Serializable
data class ReplyPreviewDto(
    val id: String,
    val senderId: String,
    val senderName: String,
    val type: String = "text",
    val body: String? = null,
)

@Serializable
data class MessageDto(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val clientMsgId: String? = null,
    val type: String = "text",
    val body: String? = null,
    val mediaUrl: String? = null,
    val mediaMime: String? = null,
    val mediaSize: Int? = null,
    val status: String = "sent",
    val replyToId: String? = null,
    val replyTo: ReplyPreviewDto? = null,
    val deliveredAt: String? = null,
    val readAt: String? = null,
    val createdAt: String = "",
)

@Serializable
data class SendMessageRequest(
    val recipientId: String,
    val clientMsgId: String,
    val type: String = "text",
    val body: String? = null,
    val mediaUrl: String? = null,
    val mediaMime: String? = null,
    val mediaSize: Int? = null,
    val replyToId: String? = null,
)

@Serializable
data class SendMessageResponse(
    val message: MessageDto,
)

@Serializable
data class DeleteChatResponse(
    val ok: Boolean = true,
    val chatId: String = "",
)

@Serializable
data class ChatSummaryDto(
    val id: String,
    val updatedAt: String = "",
    val otherUser: UserDto? = null,
    val lastMessage: MessageDto? = null,
    val unreadCount: Int = 0,
)

@Serializable
data class ChatsResponse(
    val chats: List<ChatSummaryDto>,
)

@Serializable
data class CreateChatResponse(
    val chat: ChatSummaryDto,
)

@Serializable
data class MessagesResponse(
    val messages: List<MessageDto>,
)

@Serializable
data class MediaUploadResponse(
    val mediaUrl: String,
    val mimeType: String,
    val size: Int,
    val originalName: String,
)

@Serializable
data class ErrorResponse(
    val error: String = "Request failed",
)

@Serializable
data class RegisterRequest(
    val phone: String,
    val username: String,
    val displayName: String,
    val password: String,
)

@Serializable
data class LoginRequest(
    val identifier: String,
    val password: String,
)

@Serializable
data class UpdateProfileRequest(
    val displayName: String? = null,
    val about: String? = null,
    val avatarUrl: String? = null,
    val fcmToken: String? = null,
)

@Serializable
data class IceServerDto(
    val urls: List<String> = emptyList(),
    val username: String? = null,
    val credential: String? = null,
)

@Serializable
data class IceServersResponse(
    val iceServers: List<IceServerDto> = emptyList(),
)

@Serializable
data class SyncContactsRequest(
    val phones: List<String>,
)

@Serializable
data class CreateChatRequest(
    val recipientId: String,
)

data class MessageStatusEvent(
    val conversationId: String,
    val messageIds: List<String>,
    val status: String,
    val deliveredAt: String? = null,
    val readAt: String? = null,
)

data class TypingUpdateEvent(
    val conversationId: String,
    val userId: String,
    val isTyping: Boolean,
)

data class PresenceUpdateEvent(
    val userId: String,
    val isOnline: Boolean,
    val lastSeenAt: String,
)

data class SdpPayload(
    val type: String,
    val sdp: String,
)

data class IceCandidatePayload(
    val callId: String,
    val senderId: String,
    val sdpMid: String,
    val sdpMLineIndex: Int,
    val sdp: String,
)

data class IncomingCallEvent(
    val callId: String,
    val callerId: String,
    val callerUsername: String,
    val callType: String,
    val roomId: String? = null,
    val offer: SdpPayload? = null,
)

data class CallAcceptedEvent(
    val callId: String,
    val responderId: String,
    val answer: SdpPayload? = null,
)

data class ActiveCallUiState(
    val callId: String,
    val peerId: String,
    val peerName: String,
    val callType: String,
    val isOutgoing: Boolean,
    val status: String,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
)
