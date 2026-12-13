package com.patra.chat.data

import io.socket.client.Ack
import io.socket.client.IO
import io.socket.client.Socket
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

enum class SocketConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

class PatraSocketManager {
    private val json = Json { ignoreUnknownKeys = true }
    private var socket: Socket? = null

    private val _connectionState = MutableStateFlow(SocketConnectionState.DISCONNECTED)
    val connectionState: StateFlow<SocketConnectionState> = _connectionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<MessageDto>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<MessageDto> = _incomingMessages.asSharedFlow()

    private val _messageStatuses = MutableSharedFlow<MessageStatusEvent>(extraBufferCapacity = 64)
    val messageStatuses: SharedFlow<MessageStatusEvent> = _messageStatuses.asSharedFlow()

    private val _typingUpdates = MutableSharedFlow<TypingUpdateEvent>(extraBufferCapacity = 32)
    val typingUpdates: SharedFlow<TypingUpdateEvent> = _typingUpdates.asSharedFlow()

    private val _presenceUpdates = MutableSharedFlow<PresenceUpdateEvent>(extraBufferCapacity = 64)
    val presenceUpdates: SharedFlow<PresenceUpdateEvent> = _presenceUpdates.asSharedFlow()

    private val _incomingCalls = MutableSharedFlow<IncomingCallEvent>(extraBufferCapacity = 8)
    val incomingCalls: SharedFlow<IncomingCallEvent> = _incomingCalls.asSharedFlow()

    private val _callAccepted = MutableSharedFlow<CallAcceptedEvent>(extraBufferCapacity = 8)
    val callAccepted: SharedFlow<CallAcceptedEvent> = _callAccepted.asSharedFlow()

    private val _callIceCandidates = MutableSharedFlow<IceCandidatePayload>(extraBufferCapacity = 64)
    val callIceCandidates: SharedFlow<IceCandidatePayload> = _callIceCandidates.asSharedFlow()

    private val _callRejected = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val callRejected: SharedFlow<String> = _callRejected.asSharedFlow()

    private val _callEnded = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val callEnded: SharedFlow<String> = _callEnded.asSharedFlow()

    fun connect(baseUrl: String, token: String) {
        disconnect()
        _connectionState.value = SocketConnectionState.CONNECTING

        val options = IO.Options.builder()
            .setAuth(mapOf("token" to token))
            .setTransports(arrayOf("websocket", "polling"))
            .setReconnection(true)
            .setReconnectionAttempts(Int.MAX_VALUE)
            .setReconnectionDelay(1000)
            .build()

        val client = IO.socket(baseUrl, options)

        client.on(Socket.EVENT_CONNECT) {
            _connectionState.value = SocketConnectionState.CONNECTED
        }
        client.on(Socket.EVENT_DISCONNECT) {
            _connectionState.value = SocketConnectionState.DISCONNECTED
        }
        client.on(Socket.EVENT_CONNECT_ERROR) {
            _connectionState.value = SocketConnectionState.CONNECTING
        }

        client.on("message:new") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            runCatching { json.decodeFromString<MessageDto>(obj.toString()) }
                .getOrNull()
                ?.let { _incomingMessages.tryEmit(it) }
        }

        client.on("message:status") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            val conversationId = obj.optString("conversationId")
            val status = obj.optString("status")
            val arr = obj.optJSONArray("messageIds") ?: JSONArray()
            val ids = buildList {
                for (i in 0 until arr.length()) {
                    add(arr.optString(i))
                }
            }
            if (conversationId.isNotEmpty() && status.isNotEmpty()) {
                _messageStatuses.tryEmit(
                    MessageStatusEvent(
                        conversationId = conversationId,
                        messageIds = ids,
                        status = status,
                        deliveredAt = obj.optString("deliveredAt").takeIf { it.isNotEmpty() },
                        readAt = obj.optString("readAt").takeIf { it.isNotEmpty() },
                    )
                )
            }
        }

        client.on("typing:update") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            _typingUpdates.tryEmit(
                TypingUpdateEvent(
                    conversationId = obj.optString("conversationId"),
                    userId = obj.optString("userId"),
                    isTyping = obj.optBoolean("isTyping", false),
                )
            )
        }

        client.on("presence:update") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            _presenceUpdates.tryEmit(
                PresenceUpdateEvent(
                    userId = obj.optString("userId"),
                    isOnline = obj.optBoolean("isOnline", false),
                    lastSeenAt = obj.optString("lastSeenAt"),
                )
            )
        }

        client.on("call:incoming") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            val offerObj = obj.optJSONObject("offer")
            val offer = if (offerObj != null && offerObj.optString("sdp").isNotEmpty()) {
                SdpPayload(
                    type = offerObj.optString("type", "offer"),
                    sdp = offerObj.optString("sdp"),
                )
            } else {
                null
            }
            _incomingCalls.tryEmit(
                IncomingCallEvent(
                    callId = obj.optString("callId"),
                    callerId = obj.optString("callerId"),
                    callerUsername = obj.optString("callerUsername"),
                    callType = obj.optString("callType", "audio"),
                    roomId = obj.optString("roomId").takeIf { it.isNotEmpty() },
                    offer = offer,
                )
            )
        }

        client.on("call:accepted") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            val answerObj = obj.optJSONObject("answer")
            val answer = if (answerObj != null && answerObj.optString("sdp").isNotEmpty()) {
                SdpPayload(
                    type = answerObj.optString("type", "answer"),
                    sdp = answerObj.optString("sdp"),
                )
            } else {
                null
            }
            _callAccepted.tryEmit(
                CallAcceptedEvent(
                    callId = obj.optString("callId"),
                    responderId = obj.optString("responderId"),
                    answer = answer,
                )
            )
        }

        client.on("call:ice-candidate") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            val candObj = obj.optJSONObject("candidate") ?: return@on
            val sdp = candObj.optString("sdp")
            if (sdp.isEmpty()) return@on
            _callIceCandidates.tryEmit(
                IceCandidatePayload(
                    callId = obj.optString("callId"),
                    senderId = obj.optString("senderId"),
                    sdpMid = candObj.optString("sdpMid"),
                    sdpMLineIndex = candObj.optInt("sdpMLineIndex", 0),
                    sdp = sdp,
                )
            )
        }

        client.on("call:rejected") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            _callRejected.tryEmit(obj.optString("callId"))
        }

        client.on("call:ended") { args ->
            val obj = args.firstOrNull() as? JSONObject ?: return@on
            _callEnded.tryEmit(obj.optString("callId"))
        }

        socket = client
        client.connect()
    }

    fun disconnect() {
        socket?.off()
        socket?.disconnect()
        socket = null
        _connectionState.value = SocketConnectionState.DISCONNECTED
    }

    fun isConnected(): Boolean = socket?.connected() == true

    fun sendMessage(
        recipientId: String,
        conversationId: String,
        clientMsgId: String,
        type: String = "text",
        body: String? = null,
        mediaUrl: String? = null,
        mediaMime: String? = null,
        mediaSize: Int? = null,
        replyToId: String? = null,
        onResult: (Result<MessageDto>) -> Unit,
    ) {
        val current = socket
        if (current == null || !current.connected()) {
            onResult(Result.failure(IllegalStateException("Socket disconnected")))
            return
        }

        val payload = JSONObject().apply {
            put("recipientId", recipientId)
            put("conversationId", conversationId)
            put("clientMsgId", clientMsgId)
            put("type", type)
            if (body != null) put("body", body)
            if (mediaUrl != null) put("mediaUrl", mediaUrl)
            if (mediaMime != null) put("mediaMime", mediaMime)
            if (mediaSize != null) put("mediaSize", mediaSize)
            if (replyToId != null) put("replyToId", replyToId)
        }

        current.emit("message:send", payload, Ack { ackArgs ->
            val res = ackArgs.firstOrNull() as? JSONObject
            if (res != null && res.optBoolean("ok", false)) {
                val msgObj = res.optJSONObject("message")
                val parsed = msgObj?.let {
                    runCatching { json.decodeFromString<MessageDto>(it.toString()) }.getOrNull()
                }
                if (parsed != null) {
                    onResult(Result.success(parsed))
                    return@Ack
                }
            }
            val err = res?.optString("error")?.takeIf { it.isNotEmpty() } ?: "Failed to send message"
            onResult(Result.failure(IllegalStateException(err)))
        })
    }

    fun markDelivered(messageId: String) {
        val payload = JSONObject().put("messageId", messageId)
        socket?.emit("message:delivered", payload)
    }

    fun markRead(conversationId: String) {
        val payload = JSONObject().put("conversationId", conversationId)
        socket?.emit("message:read", payload)
    }

    fun sendTyping(conversationId: String, recipientId: String, isTyping: Boolean) {
        val payload = JSONObject()
            .put("conversationId", conversationId)
            .put("recipientId", recipientId)
        socket?.emit(if (isTyping) "typing:start" else "typing:stop", payload)
    }

    fun sendCallInvite(
        callId: String,
        recipientId: String,
        callType: String,
        offer: SdpPayload?,
    ) {
        val payload = JSONObject()
            .put("callId", callId)
            .put("recipientId", recipientId)
            .put("callType", callType)
            .put("roomId", callId)
        if (offer != null) {
            payload.put(
                "offer",
                JSONObject().put("type", offer.type).put("sdp", offer.sdp),
            )
        }
        socket?.emit("call:invite", payload)
    }

    fun acceptCall(callId: String, callerId: String, answer: SdpPayload?) {
        val payload = JSONObject()
            .put("callId", callId)
            .put("callerId", callerId)
            .put("roomId", callId)
        if (answer != null) {
            payload.put(
                "answer",
                JSONObject().put("type", answer.type).put("sdp", answer.sdp),
            )
        }
        socket?.emit("call:accept", payload)
    }

    fun sendIceCandidate(
        callId: String,
        peerId: String,
        sdpMid: String,
        sdpMLineIndex: Int,
        sdp: String,
    ) {
        val cand = JSONObject()
            .put("sdpMid", sdpMid)
            .put("sdpMLineIndex", sdpMLineIndex)
            .put("sdp", sdp)
        val payload = JSONObject()
            .put("callId", callId)
            .put("peerId", peerId)
            .put("candidate", cand)
        socket?.emit("call:ice-candidate", payload)
    }

    fun rejectCall(callId: String, callerId: String) {
        val payload = JSONObject()
            .put("callId", callId)
            .put("callerId", callerId)
            .put("reason", "declined")
        socket?.emit("call:reject", payload)
    }

    fun endCall(callId: String, peerId: String) {
        val payload = JSONObject()
            .put("callId", callId)
            .put("peerId", peerId)
        socket?.emit("call:end", payload)
    }
}
