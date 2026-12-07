package com.patra.chat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.patra.chat.data.ActiveCallUiState
import com.patra.chat.data.PatraRepository
import com.patra.chat.ui.components.UserAvatar
import com.patra.chat.ui.theme.PatraTeal
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

@Composable
fun ActiveCallScreen(
    call: ActiveCallUiState,
    repository: PatraRepository,
) {
    val webrtc = repository.webRtcCallManager
    val localVideoTrack by webrtc.localVideoTrack.collectAsState()
    val remoteVideoTrack by webrtc.remoteVideoTrack.collectAsState()
    val rtcStatus by webrtc.connectionStatus.collectAsState()

    val isVideo = call.callType == "video"

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0B141A),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
        ) {
            if (isVideo && remoteVideoTrack != null) {
                VideoTrackSurface(
                    videoTrack = remoteVideoTrack,
                    eglContext = webrtc.eglBase.eglBaseContext,
                    mirror = false,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PatraTeal.copy(alpha = 0.25f)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    UserAvatar(displayName = call.peerName, isOnline = true, size = 110.dp)
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = call.peerName,
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (call.status == "Connected") rtcStatus else call.status,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            if (isVideo && localVideoTrack != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .size(width = 110.dp, height = 156.dp)
                        .clip(RoundedCornerShape(14.dp)),
                ) {
                    VideoTrackSurface(
                        videoTrack = localVideoTrack,
                        eglContext = webrtc.eglBase.eglBaseContext,
                        mirror = true,
                        isOverlay = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (isVideo && remoteVideoTrack != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp),
                ) {
                    Text(
                        text = call.peerName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = rtcStatus,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CallControlButton(
                    icon = if (call.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                    label = if (call.isMuted) "Unmute" else "Mute",
                    active = call.isMuted,
                    onClick = { repository.toggleMute() },
                )

                CallControlButton(
                    icon = if (call.isSpeakerOn) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                    label = "Speaker",
                    active = call.isSpeakerOn,
                    onClick = { repository.toggleSpeaker() },
                )

                if (isVideo) {
                    CallControlButton(
                        icon = Icons.Filled.Cameraswitch,
                        label = "Flip",
                        active = false,
                        onClick = { webrtc.switchCamera() },
                    )
                }

                IconButton(
                    onClick = { repository.endActiveCall() },
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFD32F2F)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CallEnd,
                        contentDescription = "End Call",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CallControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.2f)),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Color.Black else Color.White,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = label, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun VideoTrackSurface(
    videoTrack: VideoTrack?,
    eglContext: org.webrtc.EglBase.Context,
    mirror: Boolean,
    isOverlay: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val currentTrack = remember { mutableListOf<VideoTrack?>() }

    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setMirror(mirror)
                setZOrderMediaOverlay(isOverlay)
            }
        },
        update = { renderer ->
            val prev = currentTrack.firstOrNull()
            if (prev != videoTrack) {
                prev?.removeSink(renderer)
                currentTrack.clear()
                if (videoTrack != null) {
                    videoTrack.addSink(renderer)
                    currentTrack.add(videoTrack)
                }
            }
        },
        modifier = modifier,
    )

    DisposableEffect(videoTrack) {
        onDispose {
            currentTrack.clear()
        }
    }
}
