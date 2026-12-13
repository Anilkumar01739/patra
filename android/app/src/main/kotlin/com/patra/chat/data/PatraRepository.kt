package com.patra.chat.data

import android.content.Context
import android.provider.ContactsContract
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.patra.chat.call.WebRtcCallManager
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PatraRepository(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val cache = LocalCache(appContext)
    val socketManager = PatraSocketManager()
    val webRtcCallManager = WebRtcCallManager(appContext)

    val api = PatraApiClient(
        baseUrlProvider = { cache.getBaseUrl() },
        tokenProvider = { cache.getToken() },
    )

    private val _currentUser = MutableStateFlow(cache.getUser())
    val currentUser: StateFlow<UserDto?> = _currentUser.asStateFlow()

    private val _chats = MutableStateFlow(cache.getChats())
    val chats: StateFlow<List<ChatSummaryDto>> = _chats.asStateFlow()

    private val _messagesByChat = MutableStateFlow<Map<String, List<MessageDto>>>(emptyMap())
    val messagesByChat: StateFlow<Map<String, List<MessageDto>>> = _messagesByChat.asStateFlow()

    private val _typingByChat = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val typingByChat: StateFlow<Map<String, Boolean>> = _typingByChat.asStateFlow()

    private val _activeIncomingCall = MutableStateFlow<IncomingCallEvent?>(null)
    val activeIncomingCall: StateFlow<IncomingCallEvent?> = _activeIncomingCall.asStateFlow()

    private val _activeCall = MutableStateFlow<ActiveCallUiState?>(null)
    val activeCall: StateFlow<ActiveCallUiState?> = _activeCall.asStateFlow()

    private val _activeChatId = MutableStateFlow<String?>(null)

    init {
        observeSocketEvents()
        resumeSessionIfPresent()
    }

    fun getBaseUrl(): String = cache.getBaseUrl()

    fun resolveMediaUrl(pathOrUrl: String?): String? {
        if (pathOrUrl.isNullOrBlank()) return null
        return if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            pathOrUrl
        } else {
            "${cache.getBaseUrl()}$pathOrUrl"
        }
    }

    fun setActiveChat(chatId: String?) {
        _activeChatId.value = chatId
        if (chatId != null) {
            socketManager.markRead(chatId)
            clearUnreadCount(chatId)
        }
    }

    fun resumeSessionIfPresent() {
        val token = cache.getToken() ?: return
        val user = cache.getUser() ?: return
        _currentUser.value = user
        socketManager.connect(cache.getBaseUrl(), token)
        scope.launch {
            runCatching { refreshChats() }
            syncFcmTokenIfAvailable()
        }
    }

    suspend fun login(identifier: String, password: String): UserDto {
        val res = api.login(identifier.trim(), password)
        cache.saveSession(res.token, res.user)
        _currentUser.value = res.user
        socketManager.connect(cache.getBaseUrl(), res.token)
        runCatching { refreshChats() }
        syncFcmTokenIfAvailable()
        return res.user
    }

    suspend fun register(
        phone: String,
        username: String,
        displayName: String,
        password: String,
    ): UserDto {
        val res = api.register(phone.trim(), username.trim(), displayName.trim(), password)
        cache.saveSession(res.token, res.user)
        _currentUser.value = res.user
        socketManager.connect(cache.getBaseUrl(), res.token)
        runCatching { refreshChats() }
        syncFcmTokenIfAvailable()
        return res.user
    }

    fun onNewFcmToken(token: String) {
        if (cache.getToken() == null) return
        scope.launch {
            runCatching { api.updateProfile(fcmToken = token) }
        }
    }

    private fun syncFcmTokenIfAvailable() {
        if (cache.getToken() == null) return
        runCatching {
            if (FirebaseApp.getApps(appContext).isEmpty()) return
            FirebaseMessaging.getInstance().token.addOnSuccessListener { fcmToken ->
                if (!fcmToken.isNullOrBlank()) {
                    onNewFcmToken(fcmToken)
                }
            }
        }
    }

    suspend fun updateProfile(displayName: String, about: String): UserDto {
        val res = api.updateProfile(displayName = displayName.trim(), about = about.trim())
        cache.updateUser(res.user)
        _currentUser.value = res.user
        return res.user
    }

    fun logout() {
        endActiveCall()
        socketManager.disconnect()
        cache.clearSession()
        _currentUser.value = null
        _chats.value = emptyList()
        _messagesByChat.value = emptyMap()
        _typingByChat.value = emptyMap()
        _activeIncomingCall.value = null
        _activeCall.value = null
    }

    suspend fun refreshChats(): List<ChatSummaryDto> {
        val list = api.getChats().chats
        _chats.value = list
        cache.saveChats(list)
        return list
    }

    suspend fun startOrGetChat(recipient: UserDto): ChatSummaryDto {
        val created = api.createOrGetChat(recipient.id).chat
        _chats.update { current ->
            if (current.any { it.id == created.id }) current else listOf(created) + current
        }
        return created
    }

    suspend fun deleteChat(chatId: String) {
        api.deleteChat(chatId)
        if (_activeChatId.value == chatId) {
            _activeChatId.value = null
        }
        _chats.update { current ->
            val updated = current.filterNot { it.id == chatId }
            cache.saveChats(updated)
            updated
        }
        _messagesByChat.update { it - chatId }
        _typingByChat.update { it - chatId }
        cache.removeMessages(chatId)
    }

    suspend fun loadMessages(chatId: String): List<MessageDto> {
        val cached = cache.getMessages(chatId)
        if (cached.isNotEmpty() && _messagesByChat.value[chatId].isNullOrEmpty()) {
            _messagesByChat.update { it + (chatId to cached) }
        }

        val remote = api.getMessages(chatId).messages
        _messagesByChat.update { it + (chatId to remote) }
        cache.saveMessages(chatId, remote)
        return remote
    }

    suspend fun sendTextMessage(
        recipientId: String,
        chatId: String,
        body: String,
        replyTo: ReplyPreviewDto? = null,
    ): Result<MessageDto> {
        val clientMsgId = UUID.randomUUID().toString()
        val senderId = _currentUser.value?.id.orEmpty()
        val optimistic = MessageDto(
            id = "local-$clientMsgId",
            conversationId = chatId,
            senderId = senderId,
            clientMsgId = clientMsgId,
            type = "text",
            body = body,
            status = "sending",
            replyToId = replyTo?.id,
            replyTo = replyTo,
            createdAt = Instant.now().toString(),
        )
        appendMessage(optimistic)
        updateChatLastMessage(optimistic, incrementUnread = false)

        return sendWithFallback(
            recipientId = recipientId,
            chatId = chatId,
            clientMsgId = clientMsgId,
            type = "text",
            body = body,
            replyToId = replyTo?.id,
        ).onFailure {
            markOptimisticFailed(chatId, clientMsgId)
        }
    }

    suspend fun sendImageMessage(
        recipientId: String,
        chatId: String,
        bytes: ByteArray,
        filename: String,
        mimeType: String,
        caption: String? = null,
        replyTo: ReplyPreviewDto? = null,
    ): Result<MessageDto> {
        val uploaded = runCatching { api.uploadMedia(bytes, filename, mimeType) }
            .getOrElse { return Result.failure(it) }

        val clientMsgId = UUID.randomUUID().toString()
        val senderId = _currentUser.value?.id.orEmpty()
        val optimistic = MessageDto(
            id = "local-$clientMsgId",
            conversationId = chatId,
            senderId = senderId,
            clientMsgId = clientMsgId,
            type = "image",
            body = caption?.takeIf { it.isNotBlank() },
            mediaUrl = uploaded.mediaUrl,
            mediaMime = uploaded.mimeType,
            mediaSize = uploaded.size,
            status = "sending",
            replyToId = replyTo?.id,
            replyTo = replyTo,
            createdAt = Instant.now().toString(),
        )
        appendMessage(optimistic)
        updateChatLastMessage(optimistic, incrementUnread = false)

        return sendWithFallback(
            recipientId = recipientId,
            chatId = chatId,
            clientMsgId = clientMsgId,
            type = "image",
            body = caption?.takeIf { it.isNotBlank() },
            mediaUrl = uploaded.mediaUrl,
            mediaMime = uploaded.mimeType,
            mediaSize = uploaded.size,
            replyToId = replyTo?.id,
        ).onFailure {
            markOptimisticFailed(chatId, clientMsgId)
        }
    }

    suspend fun searchUsers(query: String): List<UserDto> = api.searchUsers(query).users

    suspend fun syncPhoneContacts(): Pair<Int, List<UserDto>> {
        val phones = readDevicePhoneNumbers()
        if (phones.isEmpty()) return 0 to emptyList()
        return phones.size to api.syncContacts(phones).contacts
    }

    fun startCall(recipient: UserDto, callType: String) {
        val callId = UUID.randomUUID().toString()
        val isVideo = callType == "video"

        _activeCall.value = ActiveCallUiState(
            callId = callId,
            peerId = recipient.id,
            peerName = recipient.displayName,
            callType = callType,
            isOutgoing = true,
            status = "Ringing...",
            isSpeakerOn = isVideo,
        )

        scope.launch {
            runCatching {
                val iceServers = runCatching { api.getIceServers().iceServers }
                    .getOrDefault(emptyList())
                webRtcCallManager.startSession(iceServers, isVideo) { candidate ->
                    socketManager.sendIceCandidate(
                        callId = callId,
                        peerId = recipient.id,
                        sdpMid = candidate.sdpMid.orEmpty(),
                        sdpMLineIndex = candidate.sdpMLineIndex,
                        sdp = candidate.sdp,
                    )
                }
                val offer = webRtcCallManager.createOffer()
                socketManager.sendCallInvite(callId, recipient.id, callType, offer)
            }.onFailure {
                endActiveCall()
            }
        }
    }

    fun acceptIncomingCall() {
        val call = _activeIncomingCall.value ?: return
        _activeIncomingCall.value = null
        val isVideo = call.callType == "video"

        _activeCall.value = ActiveCallUiState(
            callId = call.callId,
            peerId = call.callerId,
            peerName = "@${call.callerUsername}",
            callType = call.callType,
            isOutgoing = false,
            status = "Connecting...",
            isSpeakerOn = isVideo,
        )

        scope.launch {
            runCatching {
                val iceServers = runCatching { api.getIceServers().iceServers }
                    .getOrDefault(emptyList())
                webRtcCallManager.startSession(iceServers, isVideo) { candidate ->
                    socketManager.sendIceCandidate(
                        callId = call.callId,
                        peerId = call.callerId,
                        sdpMid = candidate.sdpMid.orEmpty(),
                        sdpMLineIndex = candidate.sdpMLineIndex,
                        sdp = candidate.sdp,
                    )
                }
                val answer = call.offer?.let { webRtcCallManager.handleOfferAndCreateAnswer(it) }
                socketManager.acceptCall(call.callId, call.callerId, answer)
                _activeCall.update { current ->
                    if (current?.callId == call.callId) current.copy(status = "Connected") else current
                }
            }.onFailure {
                endActiveCall()
            }
        }
    }

    fun rejectIncomingCall() {
        val call = _activeIncomingCall.value ?: return
        socketManager.rejectCall(call.callId, call.callerId)
        _activeIncomingCall.value = null
    }

    fun toggleMute() {
        _activeCall.update { current ->
            if (current == null) return@update null
            val next = !current.isMuted
            webRtcCallManager.setMuted(next)
            current.copy(isMuted = next)
        }
    }

    fun toggleSpeaker() {
        _activeCall.update { current ->
            if (current == null) return@update null
            val next = !current.isSpeakerOn
            webRtcCallManager.setSpeakerEnabled(next)
            current.copy(isSpeakerOn = next)
        }
    }

    fun endActiveCall() {
        val call = _activeCall.value
        if (call != null) {
            socketManager.endCall(call.callId, call.peerId)
        }
        _activeCall.value = null
        webRtcCallManager.releaseSession()
    }

    private suspend fun sendWithFallback(
        recipientId: String,
        chatId: String,
        clientMsgId: String,
        type: String,
        body: String? = null,
        mediaUrl: String? = null,
        mediaMime: String? = null,
        mediaSize: Int? = null,
        replyToId: String? = null,
    ): Result<MessageDto> {
        if (socketManager.isConnected()) {
            val socketResult = withTimeoutOrNull(4500) {
                sendViaSocket(
                    recipientId = recipientId,
                    chatId = chatId,
                    clientMsgId = clientMsgId,
                    type = type,
                    body = body,
                    mediaUrl = mediaUrl,
                    mediaMime = mediaMime,
                    mediaSize = mediaSize,
                    replyToId = replyToId,
                )
            }
            if (socketResult != null && socketResult.isSuccess) {
                return socketResult
            }
        }

        val restResult = runCatching {
            api.sendMessageRest(
                chatId = chatId,
                payload = SendMessageRequest(
                    recipientId = recipientId,
                    clientMsgId = clientMsgId,
                    type = type,
                    body = body,
                    mediaUrl = mediaUrl,
                    mediaMime = mediaMime,
                    mediaSize = mediaSize,
                    replyToId = replyToId,
                ),
            ).message
        }
        restResult.onSuccess { msg ->
            appendMessage(msg)
            updateChatLastMessage(msg, incrementUnread = false)
        }
        return restResult
    }

    private suspend fun sendViaSocket(
        recipientId: String,
        chatId: String,
        clientMsgId: String,
        type: String,
        body: String? = null,
        mediaUrl: String? = null,
        mediaMime: String? = null,
        mediaSize: Int? = null,
        replyToId: String? = null,
    ): Result<MessageDto> = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        socketManager.sendMessage(
            recipientId = recipientId,
            conversationId = chatId,
            clientMsgId = clientMsgId,
            type = type,
            body = body,
            mediaUrl = mediaUrl,
            mediaMime = mediaMime,
            mediaSize = mediaSize,
            replyToId = replyToId,
        ) { result ->
            result.onSuccess { msg ->
                appendMessage(msg)
                updateChatLastMessage(msg, incrementUnread = false)
            }
            if (cont.isActive) {
                cont.resumeWith(Result.success(result))
            }
        }
    }

    private fun observeSocketEvents() {
        scope.launch {
            socketManager.incomingMessages.collect { msg ->
                appendMessage(msg)
                val isViewing = _activeChatId.value == msg.conversationId
                val isFromOther = msg.senderId != _currentUser.value?.id
                if (isFromOther) {
                    if (isViewing) {
                        socketManager.markRead(msg.conversationId)
                    } else {
                        socketManager.markDelivered(msg.id)
                    }
                }
                updateChatLastMessage(msg, incrementUnread = isFromOther && !isViewing)
                if (_chats.value.none { it.id == msg.conversationId }) {
                    runCatching { refreshChats() }
                }
            }
        }

        scope.launch {
            socketManager.messageStatuses.collect { event ->
                _messagesByChat.update { currentMap ->
                    val existing = currentMap[event.conversationId] ?: return@update currentMap
                    val updated = existing.map { msg ->
                        if (msg.id in event.messageIds) {
                            msg.copy(
                                status = event.status,
                                deliveredAt = event.deliveredAt ?: msg.deliveredAt,
                                readAt = event.readAt ?: msg.readAt,
                            )
                        } else {
                            msg
                        }
                    }
                    cache.saveMessages(event.conversationId, updated)
                    currentMap + (event.conversationId to updated)
                }

                _chats.update { list ->
                    list.map { chat ->
                        val last = chat.lastMessage
                        if (chat.id == event.conversationId && last != null && last.id in event.messageIds) {
                            chat.copy(lastMessage = last.copy(status = event.status))
                        } else {
                            chat
                        }
                    }
                }
            }
        }

        scope.launch {
            socketManager.typingUpdates.collect { event ->
                if (event.userId != _currentUser.value?.id) {
                    _typingByChat.update { it + (event.conversationId to event.isTyping) }
                }
            }
        }

        scope.launch {
            socketManager.presenceUpdates.collect { event ->
                _chats.update { list ->
                    val updated = list.map { chat ->
                        val other = chat.otherUser
                        if (other != null && other.id == event.userId) {
                            chat.copy(
                                otherUser = other.copy(
                                    isOnline = event.isOnline,
                                    lastSeenAt = event.lastSeenAt,
                                )
                            )
                        } else {
                            chat
                        }
                    }
                    cache.saveChats(updated)
                    updated
                }
            }
        }

        scope.launch {
            socketManager.incomingCalls.collect { call ->
                _activeIncomingCall.value = call
            }
        }

        scope.launch {
            socketManager.callAccepted.collect { accepted ->
                val current = _activeCall.value ?: return@collect
                if (current.callId == accepted.callId) {
                    accepted.answer?.let { answer ->
                        runCatching { webRtcCallManager.handleRemoteAnswer(answer) }
                    }
                    _activeCall.update { it?.copy(status = "Connected") }
                }
            }
        }

        scope.launch {
            socketManager.callIceCandidates.collect { cand ->
                if (_activeCall.value?.callId == cand.callId) {
                    webRtcCallManager.addRemoteIceCandidate(
                        sdpMid = cand.sdpMid,
                        sdpMLineIndex = cand.sdpMLineIndex,
                        sdp = cand.sdp,
                    )
                }
            }
        }

        scope.launch {
            socketManager.callRejected.collect { callId ->
                if (_activeCall.value?.callId == callId) {
                    _activeCall.value = null
                    webRtcCallManager.releaseSession()
                }
            }
        }

        scope.launch {
            socketManager.callEnded.collect { callId ->
                if (_activeIncomingCall.value?.callId == callId) {
                    _activeIncomingCall.value = null
                }
                if (_activeCall.value?.callId == callId) {
                    _activeCall.value = null
                    webRtcCallManager.releaseSession()
                }
            }
        }
    }

    private fun appendMessage(msg: MessageDto) {
        _messagesByChat.update { currentMap ->
            val baseList = currentMap[msg.conversationId] ?: cache.getMessages(msg.conversationId)
            val existingIdx = baseList.indexOfFirst {
                it.id == msg.id || (msg.clientMsgId != null && it.clientMsgId == msg.clientMsgId)
            }
            val updated = if (existingIdx >= 0) {
                val mutable = baseList.toMutableList()
                mutable[existingIdx] = msg
                mutable.toList()
            } else {
                baseList + msg
            }
            cache.saveMessages(msg.conversationId, updated)
            currentMap + (msg.conversationId to updated)
        }
    }

    private fun markOptimisticFailed(chatId: String, clientMsgId: String) {
        _messagesByChat.update { currentMap ->
            val baseList = currentMap[chatId] ?: return@update currentMap
            val updated = baseList.map {
                if (it.clientMsgId == clientMsgId && it.status == "sending") {
                    it.copy(status = "failed")
                } else {
                    it
                }
            }
            cache.saveMessages(chatId, updated)
            currentMap + (chatId to updated)
        }
    }

    private fun updateChatLastMessage(msg: MessageDto, incrementUnread: Boolean) {
        _chats.update { current ->
            val updated = current.map { chat ->
                if (chat.id == msg.conversationId) {
                    chat.copy(
                        updatedAt = msg.createdAt,
                        lastMessage = msg,
                        unreadCount = if (incrementUnread) chat.unreadCount + 1 else chat.unreadCount,
                    )
                } else {
                    chat
                }
            }.sortedByDescending { it.updatedAt }
            cache.saveChats(updated)
            updated
        }
    }

    private fun clearUnreadCount(chatId: String) {
        _chats.update { current ->
            val updated = current.map { chat ->
                if (chat.id == chatId) chat.copy(unreadCount = 0) else chat
            }
            cache.saveChats(updated)
            updated
        }
    }

    private suspend fun readDevicePhoneNumbers(): List<String> = withContext(Dispatchers.IO) {
        val numbers = linkedSetOf<String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                null,
                null,
                null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && numbers.size < 1500) {
                    if (idx >= 0) {
                        val raw = cursor.getString(idx)?.trim() ?: continue
                        val digits = raw.filter { it.isDigit() }
                        if (digits.length in 7..15) {
                            val normalized = if (raw.startsWith("+")) "+$digits" else digits
                            numbers.add(normalized)
                        }
                    }
                }
            }
        }
        numbers.toList()
    }
}
