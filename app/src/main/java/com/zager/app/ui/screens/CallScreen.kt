package com.zager.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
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
    remoteSignals: SharedFlow<String>,
    onSendSignal: (String) -> Unit,
    onEndCall: (durationSeconds: Int) -> Unit
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(false) }
    var isCamEnabled by remember { mutableStateOf(isVideo) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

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

    LaunchedEffect(callConnected, webViewRef) {
        if (callConnected && isCaller) {
            delay(400L)
            webViewRef?.evaluateJavascript("window.startWebRtcOffer && window.startWebRtcOffer();", null)
        }
    }

    LaunchedEffect(webViewRef) {
        remoteSignals.collect { signalJson ->
            val escaped = JSONObject.quote(signalJson)
            webViewRef?.evaluateJavascript("window.onRemoteSignal && window.onRemoteSignal($escaped);", null)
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
                        settings.javaScriptEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.domStorageEnabled = true
                        setBackgroundColor(android.graphics.Color.parseColor("#07090C"))
                        webChromeClient = object : WebChromeClient() {
                            override fun onPermissionRequest(request: PermissionRequest) {
                                request.grant(request.resources)
                            }
                        }
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun sendSignal(json: String) {
                                    onSendSignal(json)
                                }
                            },
                            "ZagerBridge"
                        )
                        loadDataWithBaseURL(
                            "https://zager.local/",
                            buildWebRtcHtml(isVideo),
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

private fun buildWebRtcHtml(isVideo: Boolean): String = """
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<style>
  html, body { margin:0; padding:0; width:100%; height:100%; background:#07090C; overflow:hidden; }
  #remoteVideo { width:100%; height:100%; object-fit:cover; background:#07090C; }
  #localVideo {
    position:fixed; right:16px; top:110px; width:112px; height:156px;
    border-radius:14px; object-fit:cover; background:#14181F;
    border:1.5px solid rgba(255,255,255,0.25); z-index:10;
  }
</style>
</head>
<body>
  <video id="remoteVideo" autoplay playsinline></video>
  <video id="localVideo" autoplay playsinline muted></video>
<script>
  const wantsVideo = $isVideo;
  let localStream = null;
  let pc = null;
  const pendingIce = [];

  async function initMedia() {
    if (localStream) return localStream;
    localStream = await navigator.mediaDevices.getUserMedia({ audio: true, video: wantsVideo });
    const lv = document.getElementById('localVideo');
    lv.srcObject = localStream;
    if (!wantsVideo) lv.style.display = 'none';
    return localStream;
  }

  async function ensurePc() {
    if (pc) return pc;
    await initMedia();
    pc = new RTCPeerConnection({
      iceServers: [
        { urls: 'stun:stun.l.google.com:19302' },
        { urls: 'stun:stun1.l.google.com:19302' }
      ]
    });
    localStream.getTracks().forEach(t => pc.addTrack(t, localStream));
    pc.ontrack = (ev) => { document.getElementById('remoteVideo').srcObject = ev.streams[0]; };
    pc.onicecandidate = (ev) => {
      if (ev.candidate && window.ZagerBridge) {
        window.ZagerBridge.sendSignal(JSON.stringify({ type: 'ice', candidate: ev.candidate }));
      }
    };
    return pc;
  }

  window.startWebRtcOffer = async function() {
    const conn = await ensurePc();
    const offer = await conn.createOffer();
    await conn.setLocalDescription(offer);
    if (window.ZagerBridge) {
      window.ZagerBridge.sendSignal(JSON.stringify({ type: 'offer', sdp: offer }));
    }
  };

  window.onRemoteSignal = async function(raw) {
    const msg = JSON.parse(raw);
    const conn = await ensurePc();
    if (msg.type === 'offer') {
      await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
      const ans = await conn.createAnswer();
      await conn.setLocalDescription(ans);
      if (window.ZagerBridge) {
        window.ZagerBridge.sendSignal(JSON.stringify({ type: 'answer', sdp: ans }));
      }
      while (pendingIce.length) await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift()));
    } else if (msg.type === 'answer') {
      await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
      while (pendingIce.length) await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift()));
    } else if (msg.type === 'ice' && msg.candidate) {
      if (conn.remoteDescription) await conn.addIceCandidate(new RTCIceCandidate(msg.candidate));
      else pendingIce.push(msg.candidate);
    }
  };

  window.setAudioEnabled = function(enabled) {
    if (localStream) localStream.getAudioTracks().forEach(t => t.enabled = enabled);
  };
  window.setVideoEnabled = function(enabled) {
    if (localStream) localStream.getVideoTracks().forEach(t => t.enabled = enabled);
  };
  window.closeCall = function() {
    if (pc) { pc.close(); pc = null; }
    if (localStream) { localStream.getTracks().forEach(t => t.stop()); localStream = null; }
  };
  initMedia().catch(() => {});
</script>
</body>
</html>
""".trimIndent()
