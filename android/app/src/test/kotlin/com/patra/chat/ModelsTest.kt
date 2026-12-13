package com.patra.chat

import com.patra.chat.data.AuthResponse
import com.patra.chat.data.ChatSummaryDto
import com.patra.chat.data.IceServersResponse
import com.patra.chat.data.MessageDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesIceServersResponse() {
        val raw = """
            {
              "iceServers": [
                { "urls": ["stun:stun.l.google.com:19302"] }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<IceServersResponse>(raw)
        assertEquals(1, parsed.iceServers.size)
        assertEquals("stun:stun.l.google.com:19302", parsed.iceServers.first().urls.first())
    }

    @Test
    fun parsesAuthResponseAndChatSummary() {
        val rawAuth = """
            {
              "token": "jwt-token-123",
              "user": {
                "id": "u1",
                "phone": "+919876543210",
                "username": "anil",
                "displayName": "Anil",
                "about": "Hey there!",
                "isOnline": true
              }
            }
        """.trimIndent()

        val auth = json.decodeFromString<AuthResponse>(rawAuth)
        assertEquals("jwt-token-123", auth.token)
        assertEquals("anil", auth.user.username)
        assertEquals(true, auth.user.isOnline)

        val rawChat = """
            {
              "id": "c1",
              "updatedAt": "2026-12-07T14:00:00.000Z",
              "unreadCount": 2,
              "lastMessage": {
                "id": "m1",
                "conversationId": "c1",
                "senderId": "u1",
                "type": "text",
                "body": "Namaste",
                "status": "delivered",
                "createdAt": "2026-12-07T14:00:00.000Z"
              }
            }
        """.trimIndent()

        val chat = json.decodeFromString<ChatSummaryDto>(rawChat)
        assertEquals(2, chat.unreadCount)
        assertEquals("delivered", chat.lastMessage?.status)
        assertEquals("Namaste", chat.lastMessage?.body)
    }

    @Test
    fun createsMessageDtoDefaults() {
        val msg = MessageDto(
            id = "m2",
            conversationId = "c1",
            senderId = "u2",
            body = "Hi",
        )
        assertEquals("text", msg.type)
        assertEquals("sent", msg.status)
    }

    @Test
    fun parsesReplyPreviewInMessageDto() {
        val raw = """
            {
              "id": "m3",
              "conversationId": "c1",
              "senderId": "u2",
              "type": "text",
              "body": "Haan theek hoon",
              "status": "delivered",
              "replyToId": "m1",
              "replyTo": {
                "id": "m1",
                "senderId": "u1",
                "senderName": "Anil",
                "type": "text",
                "body": "Kaise ho?"
              },
              "createdAt": "2026-12-13T12:00:00.000Z"
            }
        """.trimIndent()
        val parsed = json.decodeFromString<MessageDto>(raw)
        assertEquals("m1", parsed.replyToId)
        assertEquals("Anil", parsed.replyTo?.senderName)
        assertEquals("Kaise ho?", parsed.replyTo?.body)
    }
}
