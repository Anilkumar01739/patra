package com.patra.chat.fcm

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.patra.chat.PatraApplication

class PatraFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        (application as? PatraApplication)?.repository?.onNewFcmToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val type = data["type"]

        if (type == "call") {
            val callerName = data["callerName"] ?: data["callerUsername"] ?: "Patra User"
            val callType = data["callType"] ?: "audio"
            val callId = data["callId"] ?: "call"
            NotificationHelper.showIncomingCallNotification(
                context = applicationContext,
                callerName = callerName,
                callType = callType,
                callId = callId,
            )
            return
        }

        val title = message.notification?.title ?: data["senderName"] ?: "Patra"
        val body = message.notification?.body ?: "New message"
        NotificationHelper.showChatNotification(
            context = applicationContext,
            title = title,
            body = body,
        )
    }
}
