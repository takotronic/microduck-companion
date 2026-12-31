package org.microduck.companion.ui.main

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

/**
 * Controller bridging Kotlin (Atari Joystick, Vision & Face capture) to the live WebView
 * WebRTC session speaking Pollen's `mediad` protocol over `ws://127.0.0.1:<port>/<token>`.
 */
class DuckWebRtcController {
  private val mainHandler = Handler(Looper.getMainLooper())
  @Volatile private var webView: WebView? = null
  @Volatile var isDataChannelOpen: Boolean = false
    internal set

  internal fun attach(wv: WebView?) {
    webView = wv
    if (wv == null) isDataChannelOpen = false
  }

  /** Sends one JSON-RPC line down the live WebRTC `control` DataChannel. */
  fun sendControlLine(jsonLine: String): Boolean {
    val wv = webView ?: return false
    if (!isDataChannelOpen) return false
    val escaped = JSONObject.quote(jsonLine)
    mainHandler.post {
      wv.evaluateJavascript("window.duckSendControl && window.duckSendControl($escaped);", null)
    }
    return true
  }

  /** Snaps the current auto-rotated `<video>` frame as JPEG (max 512 px) and delivers it via callback. */
  fun captureFrame(purpose: String): Boolean {
    val wv = webView ?: return false
    val escaped = JSONObject.quote(purpose)
    mainHandler.post {
      wv.evaluateJavascript("window.duckCaptureFrame && window.duckCaptureFrame($escaped);", null)
    }
    return true
  }
}

private class DuckJsBridge(
  private val controller: DuckWebRtcController,
  private val onPhase: (String, String) -> Unit,
  private val onControlLine: (String) -> Unit,
  private val onFrameCaptured: (ByteArray, String) -> Unit,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  @JavascriptInterface
  fun onPhase(phase: String, detail: String) {
    controller.isDataChannelOpen = (phase == "connected")
    mainHandler.post { onPhase(phase, detail) }
  }

  @JavascriptInterface
  fun onControlMessage(rawJson: String) {
    mainHandler.post { onControlLine(rawJson) }
  }

  @JavascriptInterface
  fun onFrame(base64Jpeg: String, purpose: String) {
    try {
      val bytes = Base64.decode(base64Jpeg, Base64.DEFAULT)
      if (bytes.isNotEmpty()) {
        mainHandler.post { onFrameCaptured(bytes, purpose) }
      }
    } catch (_: Exception) {
    }
  }
}

/**
 * Self-contained HTML/JS WebRTC receiver implementing Pollen's exact `mediad` protocol
 * (`pollen-microduck-app/src/robot/webrtc.ts`):
 *   welcome -> list -> startSession -> sessionStarted -> peer(offer/answer + ICE) -> control DataChannel.
 * Served with `baseUrl = "http://localhost/"` so Chromium allows loopback WebSocket with zero PNA blocks.
 */
private fun buildMediadWebRtcHtml(wsUrl: String): String {
  val safeWsUrl = JSONObject.quote(wsUrl)
  return """
<!doctype html>
<html>
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1" />
<style>
  html,body{margin:0;padding:0;width:100%;height:100%;background:#111116;overflow:hidden;display:flex;align-items:center;justify-content:center;font-family:sans-serif;}
  #wrap{position:relative;width:100%;height:100%;display:flex;align-items:center;justify-content:center;overflow:hidden;}
  video{width:100%;height:100%;object-fit:contain;background:#111116;transition:transform 0.2s ease;}
  #hud{position:absolute;bottom:6px;left:8px;right:8px;color:#38E8F8;font-size:11px;font-weight:700;text-shadow:0 1px 3px #000;pointer-events:none;text-align:center;}
</style>
</head>
<body>
<div id="wrap">
  <video id="v" autoplay playsinline muted></video>
  <div id="hud">Verbinde mit Enten-Kamera…</div>
</div>
<script>
(function(){
  const WS_URL = $safeWsUrl;
  const video = document.getElementById('v');
  const hud = document.getElementById('hud');
  let ws = null, pc = null, dc = null, sessionId = null, closed = false, mountRotate = 0;

  function setPhase(p, detail) {
    hud.textContent = detail || p;
    if (window.DuckBridge) window.DuckBridge.onPhase(p, detail || '');
  }

  function applyRotate(deg) {
    mountRotate = ((deg || 0) % 360 + 360) % 360;
    if (mountRotate === 90 || mountRotate === 270) {
      video.style.transform = 'rotate(' + mountRotate + 'deg) scale(0.72)';
    } else if (mountRotate === 180) {
      video.style.transform = 'rotate(180deg)';
    } else {
      video.style.transform = '';
    }
  }

  window.duckSendControl = function(line) {
    if (dc && dc.readyState === 'open') {
      dc.send(line);
      return true;
    }
    return false;
  };

  window.duckClose = function() {
    closed = true;
    try { if (dc) dc.close(); } catch(_) {}
    try { if (pc) pc.close(); } catch(_) {}
    try { if (ws) ws.close(); } catch(_) {}
    try { if (video) video.srcObject = null; } catch(_) {}
    dc = null; pc = null; ws = null;
  };

  window.duckCaptureFrame = function(purpose) {
    if (!video.videoWidth || !video.videoHeight) return false;
    const vw = video.videoWidth, vh = video.videoHeight;
    const swap = (mountRotate === 90 || mountRotate === 270);
    const cw = swap ? vh : vw;
    const ch = swap ? vw : vh;
    const maxDim = (purpose === 'face') ? 1280 : 512;
    const scale = Math.min(1, maxDim / Math.max(cw, ch));
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(cw * scale));
    canvas.height = Math.max(1, Math.round(ch * scale));
    const ctx = canvas.getContext('2d');
    ctx.translate(canvas.width / 2, canvas.height / 2);
    ctx.rotate(mountRotate * Math.PI / 180);
    ctx.drawImage(video, -Math.round(vw * scale) / 2, -Math.round(vh * scale) / 2, Math.round(vw * scale), Math.round(vh * scale));
    const dataUrl = canvas.toDataURL('image/jpeg', purpose === 'face' ? 0.92 : 0.86);
    const b64 = dataUrl.split(',')[1] || '';
    if (b64 && window.DuckBridge) window.DuckBridge.onFrame(b64, purpose || 'vision');
    return true;
  };

  function post(obj) {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
  }

  function newPc() {
    pc = new RTCPeerConnection({ iceServers: [] });
    let mediaUp = false, chanUp = false;
    const checkReady = () => {
      if (!closed && mediaUp && chanUp) {
        setPhase('connected', 'LIVE · H.264 Kamera + Steuerkanal aktiv');
        dc.send(JSON.stringify({jsonrpc:'2.0', id:2, method:'media.video', params:{}}));
        dc.send(JSON.stringify({jsonrpc:'2.0', id:1, method:'robot.subscribe', params:{hz:2}}));
      }
    };
    pc.ontrack = (ev) => {
      if (ev.streams && ev.streams[0]) {
        video.srcObject = ev.streams[0];
        video.play().catch(()=>{});
      }
    };
    pc.onicecandidate = (ev) => {
      if (ev.candidate && sessionId) {
        post({
          type: 'peer',
          sessionId: sessionId,
          ice: { candidate: ev.candidate.candidate, sdpMLineIndex: ev.candidate.sdpMLineIndex }
        });
      }
    };
    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'connected') { mediaUp = true; checkReady(); }
      else if (pc.connectionState === 'failed') setPhase('failed', 'WebRTC-Verbindung fehlgeschlagen');
      else if (pc.connectionState === 'disconnected' || pc.connectionState === 'closed') setPhase('closed', 'Kamerastream beendet');
    };
    pc.ondatachannel = (ev) => {
      dc = ev.channel;
      dc.onopen = () => { chanUp = true; checkReady(); };
      if (dc.readyState === 'open') { chanUp = true; checkReady(); }
      dc.onclose = () => setPhase('closed', 'Steuerkanal geschlossen');
      dc.onerror = () => setPhase('failed', 'Steuerkanal-Fehler');
      dc.onmessage = (e) => {
        const raw = String(e.data || '');
        try {
          const msg = JSON.parse(raw);
          if (msg && msg.id === 2 && msg.result && typeof msg.result.rotate === 'number') {
            applyRotate(msg.result.rotate);
          } else if (msg && msg.method === 'media.video' && msg.params && typeof msg.params.rotate === 'number') {
            applyRotate(msg.params.rotate);
          }
        } catch(_) {}
        if (window.DuckBridge) window.DuckBridge.onControlMessage(raw);
      };
    };
  }

  try {
    setPhase('signalling', 'Verbinde über Noise-Tunnel…');
    ws = new WebSocket(WS_URL);
    ws.onerror = () => setPhase('failed', 'Lokaler Kamera-Tunnel antwortet nicht');
    ws.onclose = () => { if (!closed) setPhase('closed', 'Kamera-Signalisierung geschlossen'); };
    ws.onmessage = async (ev) => {
      if (closed) return;
      try {
        const msg = JSON.parse(String(ev.data));
        if (msg.type === 'welcome') {
          post({ type: 'list' });
        } else if (msg.type === 'list') {
          const prods = msg.producers || [];
          if (!prods.length) { setPhase('failed', 'Ente sendet noch kein Kamerabild (mediad)'); return; }
          if (!sessionId) {
            setPhase('negotiating', 'Handle H.264 Stream aus…');
            post({ type: 'startSession', peerId: prods[0].id });
          }
        } else if (msg.type === 'sessionStarted') {
          sessionId = msg.sessionId;
          newPc();
        } else if (msg.type === 'peer' && pc) {
          if (msg.sdp) {
            await pc.setRemoteDescription(msg.sdp);
            const ans = await pc.createAnswer();
            await pc.setLocalDescription(ans);
            post({ type: 'peer', sessionId: sessionId, sdp: { type: 'answer', sdp: ans.sdp } });
          } else if (msg.ice) {
            await pc.addIceCandidate({ candidate: msg.ice.candidate, sdpMLineIndex: msg.ice.sdpMLineIndex });
          }
        } else if (msg.type === 'error' || msg.type === 'endSession') {
          setPhase('failed', msg.details || 'Ente hat die Kamera-Sitzung beendet');
        }
      } catch(e) {
        setPhase('failed', 'Signalisierungsfehler: ' + e);
      }
    };
  } catch(e) {
    setPhase('failed', 'WebRTC-Startfehler: ' + e);
  }
})();
</script>
</body>
</html>
""".trimIndent()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DuckLiveCameraWebView(
  wsUrl: String,
  controller: DuckWebRtcController,
  onPhase: (String, String) -> Unit,
  onControlLine: (String) -> Unit,
  onFrameCaptured: (ByteArray, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val bridge = remember(wsUrl) {
    DuckJsBridge(controller, onPhase, onControlLine, onFrameCaptured)
  }
  val webViewHolder = remember { arrayOfNulls<WebView>(1) }

  DisposableEffect(wsUrl) {
    onDispose {
      controller.attach(null)
      val wv = webViewHolder[0]
      if (wv != null) {
        runCatching { wv.evaluateJavascript("window.duckClose && window.duckClose()", null) }
        runCatching { wv.stopLoading() }
        runCatching { wv.removeJavascriptInterface("DuckBridge") }
        runCatching { wv.destroy() }
        webViewHolder[0] = null
      }
    }
  }

  AndroidView(
    modifier = modifier,
    factory = { ctx ->
      WebView(ctx).apply {
        layoutParams = ViewGroup.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.MATCH_PARENT,
        )
        setBackgroundColor(android.graphics.Color.parseColor("#111116"))
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.domStorageEnabled = false
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = WebViewClient()
        webChromeClient = WebChromeClient()
        addJavascriptInterface(bridge, "DuckBridge")
        this.tag = wsUrl
        webViewHolder[0] = this
        controller.attach(this)
        loadDataWithBaseURL("http://localhost/", buildMediadWebRtcHtml(wsUrl), "text/html", "UTF-8", null)
      }
    },
    update = { wv ->
      if (wv.tag != wsUrl) {
        wv.tag = wsUrl
        webViewHolder[0] = wv
        controller.attach(wv)
        wv.loadDataWithBaseURL("http://localhost/", buildMediadWebRtcHtml(wsUrl), "text/html", "UTF-8", null)
      }
    },
  )
}
