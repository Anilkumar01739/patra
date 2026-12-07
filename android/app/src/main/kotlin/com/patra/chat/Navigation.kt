package com.patra.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.patra.chat.data.ChatSummaryDto
import com.patra.chat.data.PatraRepository
import com.patra.chat.data.UserDto
import com.patra.chat.ui.auth.AuthScreen
import com.patra.chat.ui.call.ActiveCallScreen
import com.patra.chat.ui.chat.ChatRoomScreen
import com.patra.chat.ui.chats.ChatsScreen
import com.patra.chat.ui.components.IncomingCallDialog
import com.patra.chat.ui.contacts.NewChatScreen
import com.patra.chat.ui.profile.ProfileScreen

private fun ChatSummaryDto.toRoute(): ChatRoomRoute {
    val other = otherUser
    return ChatRoomRoute(
        chatId = id,
        otherUserId = other?.id.orEmpty(),
        otherPhone = other?.phone.orEmpty(),
        otherUsername = other?.username.orEmpty(),
        otherDisplayName = other?.displayName ?: "Unknown User",
        otherAbout = other?.about.orEmpty(),
        otherIsOnline = other?.isOnline == true,
        otherLastSeenAt = other?.lastSeenAt.orEmpty(),
    )
}

@Composable
fun MainNavigation(repository: PatraRepository) {
    val context = LocalContext.current
    val startKey = if (repository.currentUser.value != null) ChatsRoute else AuthRoute
    val backStack = rememberNavBackStack(startKey)

    val incomingCall by repository.activeIncomingCall.collectAsState()
    val activeCall by repository.activeCall.collectAsState()

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        if (micGranted) {
            repository.acceptIncomingCall()
        } else {
            repository.rejectIncomingCall()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavDisplay(
            backStack = backStack,
            onBack = { backStack.removeLastOrNull() },
            entryProvider = entryProvider {
                entry<AuthRoute> {
                    AuthScreen(
                        repository = repository,
                        onAuthenticated = {
                            backStack.clear()
                            backStack.add(ChatsRoute)
                        },
                    )
                }

                entry<ChatsRoute> {
                    ChatsScreen(
                        repository = repository,
                        onOpenChat = { chat -> backStack.add(chat.toRoute()) },
                        onNewChat = { backStack.add(NewChatRoute) },
                        onOpenProfile = { backStack.add(ProfileRoute) },
                    )
                }

                entry<NewChatRoute> {
                    NewChatScreen(
                        repository = repository,
                        onBack = { backStack.removeLastOrNull() },
                        onChatReady = { chat ->
                            backStack.removeLastOrNull()
                            backStack.add(chat.toRoute())
                        },
                    )
                }

                entry<ChatRoomRoute> { key ->
                    ChatRoomScreen(
                        repository = repository,
                        chatId = key.chatId,
                        fallbackOtherUser = UserDto(
                            id = key.otherUserId,
                            phone = key.otherPhone,
                            username = key.otherUsername,
                            displayName = key.otherDisplayName,
                            about = key.otherAbout,
                            isOnline = key.otherIsOnline,
                            lastSeenAt = key.otherLastSeenAt,
                        ),
                        onBack = { backStack.removeLastOrNull() },
                    )
                }

                entry<ProfileRoute> {
                    ProfileScreen(
                        repository = repository,
                        onBack = { backStack.removeLastOrNull() },
                        onLoggedOut = {
                            backStack.clear()
                            backStack.add(AuthRoute)
                        },
                    )
                }
            },
        )

        if (activeCall != null) {
            ActiveCallScreen(
                call = activeCall!!,
                repository = repository,
            )
        }

        if (incomingCall != null) {
            val call = incomingCall!!
            IncomingCallDialog(
                call = call,
                onAccept = {
                    val required = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (call.callType == "video") add(Manifest.permission.CAMERA)
                    }
                    val allGranted = required.all { perm ->
                        ContextCompat.checkSelfPermission(context, perm) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                    if (allGranted) {
                        repository.acceptIncomingCall()
                    } else {
                        callPermissionLauncher.launch(required.toTypedArray())
                    }
                },
                onReject = { repository.rejectIncomingCall() },
            )
        }
    }
}
