package com.zager.app.util

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.OutputStream

data class P2PTransferSession(
    val transferId: String,
    val peerId: String,
    val isSender: Boolean,
    val fileUri: Uri? = null,
    val fileName: String,
    val fileSizeBytes: Long,
    val mimeType: String
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun P2PFileTransferHost(
    context: Context,
    session: P2PTransferSession,
    peerAccepted: Boolean,
    remoteSignals: SharedFlow<Pair<String, String>>,
    onSendSignal: (transferId: String, peerId: String, signalJson: String) -> Unit,
    onProgress: (Float, String) -> Unit,
    onCompleted: (success: Boolean, message: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var outStream by remember { mutableStateOf<OutputStream?>(null) }
    var receivedBytes by remember { mutableStateOf(0L) }

    LaunchedEffect(peerAccepted, webViewRef) {
        if (peerAccepted && session.isSender && webViewRef != null) {
            webViewRef?.evaluateJavascript("window.startP2POffer && window.startP2POffer();", null)
        }
    }

    LaunchedEffect(webViewRef) {
        remoteSignals.collect { (tid, signalJson) ->
            if (tid == session.transferId) {
                val quoted = JSONObject.quote(signalJson)
                webViewRef?.evaluateJavascript("window.onP2PSignal && window.onP2PSignal($quoted);", null)
            }
        }
    }

    DisposableEffect(session.transferId) {
        onDispose {
            runCatching { outStream?.close() }
            webViewRef?.evaluateJavascript("window.closeP2P && window.closeP2P();", null)
            webViewRef?.destroy()
        }
    }

    AndroidView(
        modifier = Modifier.size(1.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun sendSignal(json: String) {
                            onSendSignal(session.transferId, session.peerId, json)
                        }

                        @JavascriptInterface
                        fun onChannelReady() {
                            if (!session.isSender || session.fileUri == null) return
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    val buffer = ByteArray(24 * 1024) // 24KB raw -> ~32KB base64
                                    var sent = 0L
                                    context.contentResolver.openInputStream(session.fileUri)?.use { input ->
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read <= 0) break
                                            val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                                            val quoted = JSONObject.quote(b64)
                                            webViewRef?.post {
                                                webViewRef?.evaluateJavascript("window.sendP2PChunk($quoted);", null)
                                            }
                                            sent += read
                                            val p = if (session.fileSizeBytes > 0L) {
                                                (sent.toFloat() / session.fileSizeBytes.toFloat()).coerceIn(0f, 1f)
                                            } else 0.5f
                                            onProgress(p, "Đang truyền P2P: ${FileUtils.formatFileSize(sent)}")
                                            // Yield gently so WebRTC buffer stays smooth
                                            kotlinx.coroutines.delay(6)
                                        }
                                    }
                                    webViewRef?.post {
                                        webViewRef?.evaluateJavascript("window.sendP2PDone();", null)
                                    }
                                    onCompleted(true, "Đã truyền xong ${session.fileName} trực tiếp P2P!")
                                }.onFailure { err ->
                                    onCompleted(false, "Lỗi truyền P2P: ${err.message}")
                                }
                            }
                        }

                        @JavascriptInterface
                        fun onReceiveChunk(b64: String) {
                            runCatching {
                                if (outStream == null) {
                                    outStream = FileUtils.openDownloadsOutputStream(
                                        context,
                                        session.fileName,
                                        session.mimeType
                                    )
                                }
                                val bytes = Base64.decode(b64, Base64.NO_WRAP)
                                outStream?.write(bytes)
                                receivedBytes += bytes.size
                                val p = if (session.fileSizeBytes > 0L) {
                                    (receivedBytes.toFloat() / session.fileSizeBytes.toFloat()).coerceIn(0f, 1f)
                                } else 0.5f
                                onProgress(p, "Đang nhận P2P: ${FileUtils.formatFileSize(receivedBytes)}")
                            }
                        }

                        @JavascriptInterface
                        fun onReceiveDone() {
                            runCatching {
                                outStream?.flush()
                                outStream?.close()
                                outStream = null
                            }
                            onCompleted(true, "Đã lưu ${session.fileName} vào Downloads/Zager")
                        }
                    },
                    "ZagerP2P"
                )
                loadDataWithBaseURL("https://zager.local/", buildP2PHtml(), "text/html", "UTF-8", null)
                webViewRef = this
            }
        }
    )
}

private fun buildP2PHtml(): String = """
<!DOCTYPE html>
<html>
<body>
<script>
  let pc = null;
  let dc = null;
  const pendingIce = [];

  function ensurePc() {
    if (pc) return pc;
    pc = new RTCPeerConnection({
      iceServers: [
        { urls: 'stun:stun.l.google.com:19302' },
        { urls: 'stun:stun1.l.google.com:19302' }
      ]
    });
    pc.onicecandidate = (ev) => {
      if (ev.candidate && window.ZagerP2P) {
        window.ZagerP2P.sendSignal(JSON.stringify({ type: 'ice', candidate: ev.candidate }));
      }
    };
    pc.ondatachannel = (ev) => {
      setupChannel(ev.channel);
    };
    return pc;
  }

  function setupChannel(channel) {
    dc = channel;
    dc.onopen = () => {
      if (window.ZagerP2P) window.ZagerP2P.onChannelReady();
    };
    dc.onmessage = (ev) => {
      if (ev.data === '__DONE__') {
        if (window.ZagerP2P) window.ZagerP2P.onReceiveDone();
      } else {
        if (window.ZagerP2P) window.ZagerP2P.onReceiveChunk(ev.data);
      }
    };
  }

  window.startP2POffer = async function() {
    const conn = ensurePc();
    setupChannel(conn.createDataChannel('zager_file', { ordered: true }));
    const offer = await conn.createOffer();
    await conn.setLocalDescription(offer);
    if (window.ZagerP2P) {
      window.ZagerP2P.sendSignal(JSON.stringify({ type: 'offer', sdp: offer }));
    }
  };

  window.onP2PSignal = async function(raw) {
    const msg = JSON.parse(raw);
    const conn = ensurePc();
    if (msg.type === 'offer') {
      await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
      const ans = await conn.createAnswer();
      await conn.setLocalDescription(ans);
      if (window.ZagerP2P) {
        window.ZagerP2P.sendSignal(JSON.stringify({ type: 'answer', sdp: ans }));
      }
      while (pendingIce.length) {
        await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift()));
      }
    } else if (msg.type === 'answer') {
      await conn.setRemoteDescription(new RTCSessionDescription(msg.sdp));
      while (pendingIce.length) {
        await conn.addIceCandidate(new RTCIceCandidate(pendingIce.shift()));
      }
    } else if (msg.type === 'ice' && msg.candidate) {
      if (conn.remoteDescription) {
        await conn.addIceCandidate(new RTCIceCandidate(msg.candidate));
      } else {
        pendingIce.push(msg.candidate);
      }
    }
  };

  window.sendP2PChunk = function(b64) {
    if (dc && dc.readyState === 'open') dc.send(b64);
  };

  window.sendP2PDone = function() {
    if (dc && dc.readyState === 'open') dc.send('__DONE__');
  };

  window.closeP2P = function() {
    if (dc) { dc.close(); dc = null; }
    if (pc) { pc.close(); pc = null; }
  };
</script>
</body>
</html>
""".trimIndent()
