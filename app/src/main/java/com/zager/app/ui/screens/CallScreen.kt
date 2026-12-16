package com.zager.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject
import java.util.Locale

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CallScreen(
    peerName: String,
    callId: String,
    isVideo: Boolean,
    isCaller: Boolean,
    callConnected: Boolean,
    remoteSignals: SharedFlow<Pair<String, String>>,
    onSendSignal: (String) -> Unit,
    onEndCall: (durationSeconds: Int) -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var isMuted by remember { mutableStateOf(false) }
    var isCamEnabled by remember { mutableStateOf(isVideo) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webPageReady by remember { mutableStateOf(false) }
    var iceStateText by remember { mutableStateOf<String?>(null) }
    val pendingSignals = remember(callId) { mutableListOf<String>() }

    var hasAudio by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasAudio = result[Manifest.permission.RECORD_AUDIO] ?: hasAudio
        hasCamera = result[Manifest.permission.CAMERA] ?: hasCamera
    }

    LaunchedEffect(Unit) {
        val needed = buildList {
            if (!hasAudio) add(Manifest.permission.RECORD_AUDIO)
            if (isVideo && !hasCamera) add(Manifest.permission.CAMERA)
        }
        if (needed.isNotEmpty()) permLauncher.launch(needed.toTypedArray())
    }

    LaunchedEffect(callConnected) {
        if (callConnected) {
            while (true) {
                delay(1_000L)
                elapsedSeconds += 1
            }
        }
    }

    // Flush queued signals and kick off offer once WebView JS is ready
    LaunchedEffect(webPageReady, callConnected, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!webPageReady) return@LaunchedEffect

        if (pendingSignals.isNotEmpty()) {
            val copy = pendingSignals.toList()
            pendingSignals.clear()
            copy.forEach { sig ->
                val escaped = JSONObject.quote(sig)
                wv.evaluateJavascript("window.onRemoteSignal && window.onRemoteSignal($escaped);", null)
            }
        }

        if (callConnected) {
            if (isCaller) {
                wv.evaluateJavascript("window.startWebRtcOffer && window.startWebRtcOffer();", null)
            } else {
                wv.evaluateJavascript("window.notifyPeerReady && window.notifyPeerReady();", null)
            }
        }
    }

    // Collect incoming WebRTC signals for this callId without ever dropping early offers
    LaunchedEffect(callId, remoteSignals) {
        remoteSignals.collect { (sigCallId, signalJson) ->
            if (sigCallId != callId) return@collect
            val wv = webViewRef
            if (wv != null && webPageReady) {
                val escaped = JSONObject.quote(signalJson)
                mainHandler.post {
                    wv.evaluateJavascript("window.onRemoteSignal && window.onRemoteSignal($escaped);", null)
                }
            } else {
                pendingSignals.add(signalJson)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.evaluateJavascript("window.closeCall && window.closeCall();", null)
            webViewRef?.destroy()
        }
    }

    val durationText = remember(elapsedSeconds) {
        String.format(Locale.US, "%02d:%02d", elapsedSeconds / 60, elapsedSeconds % 60)
    }

    val readyForWebRtc = hasAudio && (!isVideo || hasCamera)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07090C))
    ) {
        if (readyForWebRtc) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        settings.javaScriptEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.domStorageEnabled = true
                        settings.allowContentAccess = true
                        settings.allowFileAccess = true
                        setBackgroundColor(android.graphics.Color.parseColor("#07090C"))
                        webChromeClient = object : WebChromeClient() {
                            override fun onPermissionRequest(request: PermissionRequest) {
                                mainHandler.post {
                                    runCatching { request.grant(request.resources) }
                                }
                            }
                        }
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun sendSignal(json: String) {
                                    mainHandler.post { onSendSignal(json) }
                                }

                                @JavascriptInterface
                                fun onPageReady() {
                                    mainHandler.post { webPageReady = true }
                                }

                                @JavascriptInterface
                                fun onStateChange(stateText: String) {
                                    mainHandler.post { iceStateText = stateText }
                                }
                            },
                            "ZagerBridge"
                        )
                        loadDataWithBaseURL(
                            "https://zager-server.24hpage.workers.dev/",
                            buildWebRtcHtml(isVideo, isCaller),
                            "text/html",
                            "UTF-8",
                            null
                        )
                        webViewRef = this
                    }
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = peerName, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    !callConnected && isCaller -> "Đang đổ chuông..."
                    iceStateText != null && callConnected -> "${iceStateText} • $durationText"
                    !callConnected -> "Đang kết nối WebRTC..."
                    else -> "Đang gọi • $durationText"
                },
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium
            )

            if (!readyForWebRtc) {
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Cần cấp quyền Micro & Camera để gọi trực tuyến",
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
                        }
                    ) { Text("Cấp quyền") }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                CallButton(
                    icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    label = if (isMuted) "Đã tắt mic" else "Micro",
                    active = !isMuted,
                    onClick = {
                        isMuted = !isMuted
                        webViewRef?.evaluateJavascript("window.setAudioEnabled && window.setAudioEnabled(${!isMuted});", null)
                    }
                )
                CallButton(
                    icon = if (isCamEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                    label = if (isCamEnabled) "Camera bật" else "Camera tắt",
                    active = isCamEnabled,
                    onClick = {
                        isCamEnabled = !isCamEnabled
                        webViewRef?.evaluateJavascript("window.setVideoEnabled && window.setVideoEnabled($isCamEnabled);", null)
                    }
                )
                if (isVideo) {
                    CallButton(
                        icon = Icons.Rounded.Cameraswitch,
                        label = "Đổi cam",
                        active = true,
                        onClick = {
                            webViewRef?.evaluateJavascript("window.switchCamera && window.switchCamera();", null)
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFEF4444))
                    .clickable { onEndCall(elapsedSeconds) },
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = Icons.Rounded.CallEnd, contentDescription = "Kết thúc", tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
    }
}

@Composable
private fun CallButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (active) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) { Icon(imageVector = icon, contentDescription = label, tint = Color.White) }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = label, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
    }
}

private fun buildWebRtcHtml(isVideo: Boolean, isCaller: Boolean): String = """
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<style>
  html, body { margin:0; padding:0; width:100%; height:100%; background:#07090C; overflow:hidden; }
  #remoteVideo { position:fixed; inset:0; width:100%; height:100%; object-fit:cover; background:#07090C; }
  #localVideo {
    position:fixed; right:16px; top:112px; width:112px; height:156px;
    border-radius:14px; object-fit:cover; background:#14181F;
    border:1.5px solid rgba(255,255,255,0.28); z-index:10; transform:scaleX(-1);
  }
</style>
</head>
<body>
  <video id="remoteVideo" autoplay playsinline></video>
  <video id="localVideo" autoplay playsinline muted></video>
<script>
  const wantsVideo = $isVideo;
  const amCaller = $isCaller;
  const ICE_CONFIG = {
    iceServers: [
      { urls: 'stun:stun.cloudflare.com:3478' },
      { urls: 'stun:stun.l.google.com:19302' },
      { urls: 'stun:stun1.l.google.com:19302' },
      {
        urls: [
          'turn:openrelay.metered.ca:80',
          'turn:openrelay.metered.ca:443',
          'turn:openrelay.metered.ca:443?transport=tcp'
        ],
        username: 'openrelayproject',
        credential: 'openrelayproject'
      }
    ],
    iceCandidatePoolSize: 6
  };

  let localStream = null;
  let remoteStream = new MediaStream();
  let pc = null;
  let facingMode = 'user';
  let hasReceivedAnswer = false;
  let offerSent = false;
  let retryTimer = null;
  const pendingIce = [];

  const remoteVideo = document.getElementById('remoteVideo');
  const localVideo = document.getElementById('localVideo');
  remoteVideo.srcObject = remoteStream;

  function reportState(txt) {
    if (window.ZagerBridge && window.ZagerBridge.onStateChange) {
      window.ZagerBridge.onStateChange(txt);
    }
  }

  async function initMedia() {
    if (localStream) return localStream;
    try {
      localStream = await navigator.mediaDevices.getUserMedia({
        audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
        video: wantsVideo ? { facingMode: facingMode, width: { ideal: 720 }, height: { ideal: 1280 } } : false
      });
    } catch (e) {
      localStream = await navigator.mediaDevices.getUserMedia({ audio: true, video: wantsVideo });
    }
    localVideo.srcObject = localStream;
    localVideo.play().catch(() => {});
    if (!wantsVideo) localVideo.style.display = 'none';
    return localStream;
  }

  async function ensurePc() {
    if (pc) return pc;
    await initMedia();
    pc = new RTCPeerConnection(ICE_CONFIG);
    localStream.getTracks().forEach(t => pc.addTrack(t, localStream));

    pc.ontrack = (ev) => {
      if (ev.streams && ev.streams[0]) {
        ev.streams[0].getTracks().forEach(t => {
          if (!remoteStream.getTracks().some(x => x.id === t.id)) remoteStream.addTrack(t);
        });
      } else if (ev.track) {
        if (!remoteStream.getTracks().some(x => x.id === ev.track.id)) remoteStream.addTrack(ev.track);
      }
      remoteVideo.srcObject = remoteStream;
      remoteVideo.play().catch(() => {});
      reportState('Đã kết nối HD');
    };

    pc.onicecandidate = (ev) => {
      if (ev.candidate && window.ZagerBridge) {
        window.ZagerBridge.sendSignal(JSON.stringify({ type: 'ice', candidate: ev.candidate }));
      }
    };

    pc.oniceconnectionstatechange = () => {
      const s = pc.iceConnectionState;
      if (s === 'connected' || s === 'completed') {
        reportState('Đã kết nối HD');
        remoteVideo.play().catch(() => {});
      } else if (s === 'checking') {
        reportState('Đang thiết lập kết nối...');
      } else if (s === 'disconnected' || s === 'failed') {
        reportState('Đang kết nối lại...');
        if (amCaller && pc.restartIce) {
          try { pc.restartIce(); } catch {}
        }
      }
    };

    return pc;
  }

  window.notifyPeerReady = async function() {
    await ensurePc();
    if (window.ZagerBridge) {
      window.ZagerBridge.sendSignal(JSON.stringify({ type: 'ready' }));
    }
  };

  window.startWebRtcOffer = async function(force) {
    if (!amCaller) return;
    if (hasReceivedAnswer && !force) return;
    const conn = await ensurePc();
    if (offerSent && !force && conn.signalingState === 'have-local-offer') {
      if (conn.localDescription && window.ZagerBridge) {
        window.ZagerBridge.sendSignal(JSON.stringify({ type: 'offer', sdp: conn.localDescription }));
      }
      return;
    }
    offerSent = true;
    reportState('Đang kết nối hình ảnh...');
    const offer = await conn.createOffer({ offerToReceiveAudio: true, offerToReceiveVideo: wantsVideo });
    await conn.setLocalDescription(offer);
    if (window.ZagerBridge) {
      window.ZagerBridge.sendSignal(JSON.stringify({ type: 'offer', sdp: offer }));
    }
    if (retryTimer) clearTimeout(retryTimer);
    retryTimer = setTimeout(() => {
      if (!hasReceivedAnswer && pc && pc.localDescription && window.ZagerBridge) {
        window.ZagerBridge.sendSignal(JSON.stringify({ type: 'offer', sdp: pc.localDescription }));
      }
    }, 2200);
  };

  window.onRemoteSignal = async function(raw) {
    try {
      const msg = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (msg.type === 'ready') {
        if (amCaller && !hasReceivedAnswer) {
          await window.startWebRtcOffer(true);
        }
        return;
      }
      const conn = await ensurePc();
      if (msg.type === 'offer') {
        if (conn.signalingState !== 'stable') {
          await conn.setLocalDescription({ type: 'rollback' }).catch(() => {});
        }
        await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
        const ans = await conn.createAnswer();
        await conn.setLocalDescription(ans);
        if (window.ZagerBridge) {
          window.ZagerBridge.sendSignal(JSON.stringify({ type: 'answer', sdp: ans }));
        }
        while (pendingIce.length) {
          await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift())).catch(() => {});
        }
      } else if (msg.type === 'answer') {
        hasReceivedAnswer = true;
        if (retryTimer) { clearTimeout(retryTimer); retryTimer = null; }
        if (conn.signalingState === 'have-local-offer') {
          await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
          while (pendingIce.length) {
            await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift())).catch(() => {});
          }
        }
      } else if (msg.type === 'ice' && msg.candidate) {
        if (conn.remoteDescription) {
          await conn.addIceCandidate(new RTCIceCandidate(msg.candidate)).catch(() => {});
        } else {
          pendingIce.push(msg.candidate);
        }
      }
    } catch (e) {
      console.error('Signal error', e);
    }
  };

  window.setAudioEnabled = function(enabled) {
    if (localStream) localStream.getAudioTracks().forEach(t => t.enabled = enabled);
  };

  window.setVideoEnabled = function(enabled) {
    if (localStream) localStream.getVideoTracks().forEach(t => t.enabled = enabled);
  };

  window.switchCamera = async function() {
    if (!wantsVideo || !localStream) return;
    facingMode = facingMode === 'user' ? 'environment' : 'user';
    localVideo.style.transform = facingMode === 'user' ? 'scaleX(-1)' : 'none';
    try {
      const newStream = await navigator.mediaDevices.getUserMedia({ video: { facingMode }, audio: false });
      const newTrack = newStream.getVideoTracks()[0];
      const oldTrack = localStream.getVideoTracks()[0];
      if (pc) {
        const sender = pc.getSenders().find(s => s.track && s.track.kind === 'video');
        if (sender && newTrack) await sender.replaceTrack(newTrack);
      }
      if (oldTrack) {
        localStream.removeTrack(oldTrack);
        oldTrack.stop();
      }
      if (newTrack) localStream.addTrack(newTrack);
      localVideo.srcObject = localStream;
    } catch (e) {}
  };

  window.closeCall = function() {
    if (retryTimer) { clearTimeout(retryTimer); retryTimer = null; }
    if (pc) { pc.close(); pc = null; }
    if (localStream) { localStream.getTracks().forEach(t => t.stop()); localStream = null; }
  };

  initMedia()
    .then(() => {
      if (window.ZagerBridge && window.ZagerBridge.onPageReady) {
        window.ZagerBridge.onPageReady();
      }
    })
    .catch(() => {
      if (window.ZagerBridge && window.ZagerBridge.onPageReady) {
        window.ZagerBridge.onPageReady();
      }
    });
</script>
</body>
</html>
""".trimIndent()
