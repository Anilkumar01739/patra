package com.patra.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.patra.chat.data.IncomingCallEvent
import com.patra.chat.ui.theme.PatraGreen
import com.patra.chat.ui.theme.PatraTealLight
import com.patra.chat.ui.theme.PatraTickReadBlue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.absoluteValue

private val avatarPalette = listOf(
    Color(0xFF128C7E),
    Color(0xFF00897B),
    Color(0xFF1E88E5),
    Color(0xFF5E35B1),
    Color(0xFFD81B60),
    Color(0xFFF4511E),
)

private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a")

fun formatShortTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        Instant.parse(iso)
            .atZone(ZoneId.systemDefault())
            .format(timeFormatter)
    }.getOrDefault("")
}

@Composable
fun UserAvatar(
    displayName: String,
    isOnline: Boolean = false,
    size: Dp = 46.dp,
) {
    val bgColor = avatarPalette[displayName.hashCode().absoluteValue % avatarPalette.size]
    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"

    Box(modifier = Modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = if (size >= 48.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
            )
        }
        if (isOnline) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(PatraGreen)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

@Composable
fun MessageTickIcon(
    status: String,
    modifier: Modifier = Modifier,
) {
    val (icon, tint) = when (status) {
        "sending" -> Icons.Filled.Schedule to MaterialTheme.colorScheme.onSurfaceVariant
        "failed" -> Icons.Filled.ErrorOutline to MaterialTheme.colorScheme.error
        "read" -> Icons.Filled.DoneAll to PatraTickReadBlue
        "delivered" -> Icons.Filled.DoneAll to MaterialTheme.colorScheme.onSurfaceVariant
        else -> Icons.Filled.Check to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(
        imageVector = icon,
        contentDescription = status,
        tint = tint,
        modifier = modifier.size(16.dp),
    )
}

@Composable
fun IncomingCallDialog(
    call: IncomingCallEvent,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onReject,
        icon = {
            Icon(
                imageVector = if (call.callType == "video") Icons.Filled.Videocam else Icons.Filled.Call,
                contentDescription = null,
                tint = PatraTealLight,
                modifier = Modifier.size(34.dp),
            )
        },
        title = {
            Text(text = "Incoming ${call.callType.replaceFirstChar { it.uppercase() }} Call")
        },
        text = {
            Text(text = "@${call.callerUsername} is calling you on Patra")
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(containerColor = PatraGreen),
            ) {
                Text("Accept")
            }
        },
        dismissButton = {
            TextButton(onClick = onReject) {
                Text("Decline", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
fun DeleteChatDialog(
    displayName: String,
    isDeleting: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(30.dp),
            )
        },
        title = { Text("Delete chat with $displayName?") },
        text = {
            Text("This removes $displayName from your chats list and clears your message history on this account.")
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isDeleting,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text(if (isDeleting) "Deleting..." else "Delete")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isDeleting,
            ) {
                Text("Cancel")
            }
        },
    )
}
