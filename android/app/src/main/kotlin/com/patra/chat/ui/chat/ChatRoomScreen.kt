package com.patra.chat.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.patra.chat.data.MessageDto
import com.patra.chat.data.PatraRepository
import com.patra.chat.data.UserDto
import com.patra.chat.ui.components.MessageTickIcon
import com.patra.chat.ui.components.UserAvatar
import com.patra.chat.ui.components.formatShortTime
import com.patra.chat.ui.theme.PatraChatBgDark
import com.patra.chat.ui.theme.PatraChatBgLight
import com.patra.chat.ui.theme.PatraMintBubbleDark
import com.patra.chat.ui.theme.PatraMintBubbleLight
import com.patra.chat.ui.theme.PatraTeal
import com.patra.chat.ui.theme.PatraTealLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatRoomScreen(
    repository: PatraRepository,
    chatId: String,
    fallbackOtherUser: UserDto,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val currentUser by repository.currentUser.collectAsState()
    val chats by repository.chats.collectAsState()
    val messagesMap by repository.messagesByChat.collectAsState()
    val typingMap by repository.typingByChat.collectAsState()

    val liveOtherUser = chats.firstOrNull { it.id == chatId }?.otherUser ?: fallbackOtherUser
    val messages = messagesMap[chatId].orEmpty()
    val isOtherTyping = typingMap[chatId] == true

    var draft by remember { mutableStateOf("") }
    var isUploading by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var pendingCallType by remember { mutableStateOf<String?>(null) }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val callType = pendingCallType ?: return@rememberLauncherForActivityResult
        pendingCallType = null
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        val camGranted = callType != "video" || grants[Manifest.permission.CAMERA] == true
        if (micGranted && camGranted) {
            repository.startCall(liveOtherUser, callType)
        } else {
            errorBanner = "Microphone/Camera permission is required for calls"
        }
    }

    fun requestAndStartCall(callType: String) {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (callType == "video") add(Manifest.permission.CAMERA)
        }
        val granted = perms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) {
            repository.startCall(liveOtherUser, callType)
        } else {
            pendingCallType = callType
            callPermissionLauncher.launch(perms.toTypedArray())
        }
    }

    DisposableEffect(chatId) {
        repository.setActiveChat(chatId)
        onDispose {
            repository.socketManager.sendTyping(chatId, liveOtherUser.id, false)
            repository.setActiveChat(null)
        }
    }

    LaunchedEffect(chatId) {
        runCatching { repository.loadMessages(chatId) }
        repository.socketManager.markRead(chatId)
    }

    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottom) {
        if (imeBottom > 0 && messages.isNotEmpty()) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    LaunchedEffect(draft) {
        if (draft.isNotEmpty()) {
            repository.socketManager.sendTyping(chatId, liveOtherUser.id, true)
            delay(1800)
            repository.socketManager.sendTyping(chatId, liveOtherUser.id, false)
        } else {
            repository.socketManager.sendTyping(chatId, liveOtherUser.id, false)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isUploading = true
            errorBanner = null
            val bytesResult = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Could not read selected image")
                    bytes to mime
                }
            }

            bytesResult.onSuccess { (bytes, mime) ->
                val ext = if (mime.endsWith("png")) "png" else "jpg"
                val sendRes = repository.sendImageMessage(
                    recipientId = liveOtherUser.id,
                    chatId = chatId,
                    bytes = bytes,
                    filename = "patra_${System.currentTimeMillis()}.$ext",
                    mimeType = mime,
                )
                sendRes.onFailure { errorBanner = it.message ?: "Failed to send image" }
            }.onFailure {
                errorBanner = it.message ?: "Failed to read image"
            }
            isUploading = false
        }
    }

    val chatBg = if (isSystemInDarkTheme()) PatraChatBgDark else PatraChatBgLight

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        UserAvatar(
                            displayName = liveOtherUser.displayName,
                            isOnline = liveOtherUser.isOnline == true,
                            size = 38.dp,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = liveOtherUser.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitle = when {
                                isOtherTyping -> "typing..."
                                liveOtherUser.isOnline == true -> "online"
                                liveOtherUser.lastSeenAt.isNotBlank() ->
                                    "last seen ${formatShortTime(liveOtherUser.lastSeenAt)}"
                                else -> "@${liveOtherUser.username}"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { requestAndStartCall("audio") }) {
                        Icon(Icons.Filled.Call, contentDescription = "Audio Call")
                    }
                    IconButton(onClick = { requestAndStartCall("video") }) {
                        Icon(Icons.Filled.Videocam, contentDescription = "Video Call")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PatraTeal,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(chatBg),
        ) {
            if (errorBanner != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = errorBanner!!,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item { Spacer(modifier = Modifier.height(6.dp)) }
                items(messages, key = { it.id }) { msg ->
                    MessageBubble(
                        message = msg,
                        isMine = msg.senderId == currentUser?.id,
                        resolvedMediaUrl = repository.resolveMediaUrl(msg.mediaUrl),
                    )
                }
                item { Spacer(modifier = Modifier.height(6.dp)) }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.navigationBars
                            .union(WindowInsets.ime)
                            .union(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                    )
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Message") },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                    trailingIcon = {
                        if (isUploading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            IconButton(
                                onClick = {
                                    imagePicker.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly
                                        )
                                    )
                                },
                            ) {
                                Icon(Icons.Filled.Image, contentDescription = "Send Image")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )

                Spacer(modifier = Modifier.width(8.dp))

                IconButton(
                    onClick = {
                        val text = draft.trim()
                        if (text.isEmpty()) return@IconButton
                        draft = ""
                        errorBanner = null
                        scope.launch {
                            val res = repository.sendTextMessage(liveOtherUser.id, chatId, text)
                            res.onFailure {
                                errorBanner = it.message ?: "Failed to send message"
                                draft = text
                            }
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(PatraTealLight),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: MessageDto,
    isMine: Boolean,
    resolvedMediaUrl: String?,
) {
    val isDark = isSystemInDarkTheme()
    val bubbleColor = when {
        isMine && isDark -> PatraMintBubbleDark
        isMine -> PatraMintBubbleLight
        else -> MaterialTheme.colorScheme.surface
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(
                topStart = 14.dp,
                topEnd = 14.dp,
                bottomStart = if (isMine) 14.dp else 4.dp,
                bottomEnd = if (isMine) 4.dp else 14.dp,
            ),
            tonalElevation = 1.dp,
            modifier = Modifier.widthIn(max = 290.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                if (message.type == "image" && resolvedMediaUrl != null) {
                    AsyncImage(
                        model = resolvedMediaUrl,
                        contentDescription = "Shared photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    if (!message.body.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }

                if (!message.body.isNullOrBlank()) {
                    Text(
                        text = message.body,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatShortTime(message.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isMine) {
                        Spacer(modifier = Modifier.width(4.dp))
                        MessageTickIcon(status = message.status)
                    }
                }
            }
        }
    }
}
