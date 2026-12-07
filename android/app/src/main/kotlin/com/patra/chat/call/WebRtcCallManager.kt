package com.patra.chat.call

import android.content.Context
import android.media.AudioManager
import com.patra.chat.data.IceServerDto
import com.patra.chat.data.SdpPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

class WebRtcCallManager(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val eglBase: EglBase = EglBase.create()

    private val peerConnectionFactory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .createInitializationOptions(),
        )
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var isRemoteDescriptionSet = false
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _connectionStatus = MutableStateFlow("Connecting...")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    fun startSession(
        iceServers: List<IceServerDto>,
        isVideo: Boolean,
        onLocalIceCandidate: (IceCandidate) -> Unit,
    ) {
        releaseSession()
        configureAudioForCall(speakerOn = isVideo)

        val rtcIceServers = iceServers.flatMap { dto ->
            dto.urls.map { url ->
                PeerConnection.IceServer.builder(url).apply {
                    if (!dto.username.isNullOrBlank()) setUsername(dto.username)
                    if (!dto.credential.isNullOrBlank()) setPassword(dto.credential)
                }.createIceServer()
            }
        }.ifEmpty {
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            )
        }

        val config = PeerConnection.RTCConfiguration(rtcIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) {
                    onLocalIceCandidate(candidate)
                }
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                _connectionStatus.value = when (newState) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> "Connected"
                    PeerConnection.IceConnectionState.CHECKING -> "Connecting audio/video..."
                    PeerConnection.IceConnectionState.DISCONNECTED -> "Reconnecting..."
                    PeerConnection.IceConnectionState.FAILED -> "Connection failed"
                    else -> _connectionStatus.value
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }

        val pc = peerConnectionFactory.createPeerConnection(config, observer)
            ?: error("Unable to create PeerConnection")
        peerConnection = pc

        val streamIds = listOf("patra_stream")
        audioSource = peerConnectionFactory.createAudioSource(MediaConstraints())
        localAudioTrack = peerConnectionFactory.createAudioTrack("PATRA_AUDIO", audioSource).apply {
            setEnabled(true)
            pc.addTrack(this, streamIds)
        }

        if (isVideo) {
            setupLocalVideo(pc, streamIds)
        }
    }

    suspend fun createOffer(): SdpPayload {
        val pc = peerConnection ?: error("PeerConnection not initialized")
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val offer = suspendCreateSdp { observer -> pc.createOffer(observer, constraints) }
        suspendSetSdp { observer -> pc.setLocalDescription(observer, offer) }
        return SdpPayload(type = "offer", sdp = offer.description)
    }

    suspend fun handleOfferAndCreateAnswer(offer: SdpPayload): SdpPayload {
        val pc = peerConnection ?: error("PeerConnection not initialized")
        val remoteSdp = SessionDescription(SessionDescription.Type.OFFER, offer.sdp)
        suspendSetSdp { observer -> pc.setRemoteDescription(observer, remoteSdp) }
        isRemoteDescriptionSet = true
        flushPendingCandidates()

        val answer = suspendCreateSdp { observer -> pc.createAnswer(observer, MediaConstraints()) }
        suspendSetSdp { observer -> pc.setLocalDescription(observer, answer) }
        return SdpPayload(type = "answer", sdp = answer.description)
    }

    suspend fun handleRemoteAnswer(answer: SdpPayload) {
        val pc = peerConnection ?: return
        val remoteSdp = SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)
        suspendSetSdp { observer -> pc.setRemoteDescription(observer, remoteSdp) }
        isRemoteDescriptionSet = true
        flushPendingCandidates()
    }

    fun addRemoteIceCandidate(sdpMid: String, sdpMLineIndex: Int, sdp: String) {
        val candidate = IceCandidate(sdpMid, sdpMLineIndex, sdp)
        val pc = peerConnection
        if (pc != null && isRemoteDescriptionSet) {
            pc.addIceCandidate(candidate)
        } else {
            pendingRemoteCandidates.add(candidate)
        }
    }

    fun setMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        audioManager.isSpeakerphoneOn = enabled
    }

    fun switchCamera() {
        videoCapturer?.switchCamera(null)
    }

    fun releaseSession() {
        isRemoteDescriptionSet = false
        pendingRemoteCandidates.clear()

        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null

        _localVideoTrack.value = null
        _remoteVideoTrack.value = null

        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null

        runCatching { audioSource?.dispose() }
        audioSource = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null

        _connectionStatus.value = "Connecting..."
        runCatching {
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun setupLocalVideo(pc: PeerConnection, streamIds: List<String>) {
        val enumerator = Camera2Enumerator(appContext)
        val deviceNames = enumerator.deviceNames
        val chosen = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: deviceNames.firstOrNull()
            ?: return

        val capturer = enumerator.createCapturer(chosen, null) ?: return
        videoCapturer = capturer
        val helper = SurfaceTextureHelper.create("PatraVideoCapture", eglBase.eglBaseContext)
        surfaceTextureHelper = helper

        val source = peerConnectionFactory.createVideoSource(capturer.isScreencast)
        videoSource = source
        capturer.initialize(helper, appContext, source.capturerObserver)
        capturer.startCapture(640, 480, 30)

        val track = peerConnectionFactory.createVideoTrack("PATRA_VIDEO", source).apply {
            setEnabled(true)
            pc.addTrack(this, streamIds)
        }
        _localVideoTrack.value = track
    }

    private fun configureAudioForCall(speakerOn: Boolean) {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isSpeakerphoneOn = speakerOn
        }
    }

    private fun flushPendingCandidates() {
        val pc = peerConnection ?: return
        pendingRemoteCandidates.forEach { pc.addIceCandidate(it) }
        pendingRemoteCandidates.clear()
    }

    private suspend fun suspendCreateSdp(
        block: (SdpObserver) -> Unit,
    ): SessionDescription = suspendCancellableCoroutine { cont ->
        block(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (cont.isActive && sdp != null) {
                    cont.resumeWith(Result.success(sdp))
                }
            }

            override fun onCreateFailure(error: String?) {
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IllegalStateException(error ?: "SDP create failed")))
                }
            }

            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        })
    }

    private suspend fun suspendSetSdp(
        block: (SdpObserver) -> Unit,
    ) = suspendCancellableCoroutine<Unit> { cont ->
        block(object : SdpObserver {
            override fun onSetSuccess() {
                if (cont.isActive) {
                    cont.resumeWith(Result.success(Unit))
                }
            }

            override fun onSetFailure(error: String?) {
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IllegalStateException(error ?: "SDP set failed")))
                }
            }

            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onCreateFailure(error: String?) {}
        })
    }
}
