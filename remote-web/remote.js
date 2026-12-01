(() => {
  const CHUNK_SIZE = 16 * 1024;
  const controllerDeviceId = getOrCreateBrowserId();

  let idToken = "";
  let refreshToken = "";
  let currentEmail = "";
  let ws = null;
  let shouldStayConnected = false;
  let reconnectAttempts = 0;
  let iceConfig = { iceServers: [{ urls: ["stun:stun.l.google.com:19302"] }] };

  let pc = null;
  let controlDc = null;
  let fileDc = null;
  let targetDeviceId = "";
  let currentSessionId = "";
  let makingOffer = false;
  let negotiationTimer = null;
  let activeCategory = "airlink";
  let activeTransferId = null;
  let cancelUploadRequested = false;
  let torchEnabled = false;
  let activeVideoMode = "screen"; // "screen" or "camera"

  const incomingTransfers = new Map();

  const localhostBanner = document.getElementById("localhost-banner");
  const apiUrlInput = document.getElementById("api-url");
  const fbKeyInput = document.getElementById("fb-key");
  const emailInput = document.getElementById("auth-email");
  const passInput = document.getElementById("auth-pass");
  const authStatus = document.getElementById("auth-status");
  const authCard = document.getElementById("auth-card");
  const devicesSection = document.getElementById("devices-section");
  const sessionSection = document.getElementById("session-section");

  const connBadge = document.getElementById("conn-badge");
  const icePathPill = document.getElementById("ice-path-pill");
  const userPill = document.getElementById("user-pill");
  const signoutBtn = document.getElementById("signout-btn");
  const themeBtn = document.getElementById("theme-btn");

  const iceModeSelect = document.getElementById("ice-mode");
  const pairCodeInput = document.getElementById("pair-code");
  const pairStatus = document.getElementById("pair-status");
  const peersList = document.getElementById("peers-list");

  const sessionTitle = document.getElementById("session-title");
  const sessionStatus = document.getElementById("session-status");
  const remoteFilesEl = document.getElementById("remote-files");
  const remoteNotifsEl = document.getElementById("remote-notifs");
  const uploadStatus = document.getElementById("upload-status");
  const remoteVideo = document.getElementById("remote-video");
  const cameraVideo = document.getElementById("camera-video");
  const screenReqBtn = document.getElementById("screen-req-btn");
  const screenStopBtn = document.getElementById("screen-stop-btn");
  const camSwitchBtn = document.getElementById("cam-switch-btn");
  const camTorchBtn = document.getElementById("cam-torch-btn");
  const camSnapBtn = document.getElementById("cam-snap-btn");
  const camStopBtn = document.getElementById("cam-stop-btn");
  const progressWrap = document.getElementById("transfer-progress-wrap");
  const progressBar = document.getElementById("transfer-progress-bar");
  const progressLabel = document.getElementById("transfer-progress-label");

  if (["127.0.0.1", "localhost"].includes(window.location.hostname)) {
    localhostBanner.classList.remove("hidden");
  }

  apiUrlInput.value = localStorage.getItem("airlink_api_url") || window.location.origin;
  fbKeyInput.value = localStorage.getItem("airlink_fb_key") || "";
  if (!fbKeyInput.value && window.location.protocol.startsWith("http")) {
    fetch(`${apiBase()}/api/public-config`)
      .then((r) => (r.ok ? r.json() : null))
      .then((cfg) => {
        if (cfg && cfg.firebaseWebApiKey && !fbKeyInput.value) {
          fbKeyInput.value = cfg.firebaseWebApiKey;
        }
      })
      .catch(() => {});
  }

  if (localStorage.getItem("airlink_theme") === "light") {
    document.body.classList.add("light-theme");
    themeBtn.textContent = "Dark Mode";
  }

  themeBtn.onclick = () => {
    const isLight = document.body.classList.toggle("light-theme");
    localStorage.setItem("airlink_theme", isLight ? "light" : "dark");
    themeBtn.textContent = isLight ? "Dark Mode" : "Light Mode";
  };

  function getOrCreateBrowserId() {
    let id = localStorage.getItem("airlink_web_device_id");
    if (!id) {
      id = `Web-${Math.random().toString(36).slice(2, 10)}`;
      localStorage.setItem("airlink_web_device_id", id);
    }
    return id;
  }

  function apiBase() {
    return apiUrlInput.value.trim().replace(/\/+$/, "");
  }

  function wssBase() {
    return apiBase().replace(/^https:/, "wss:").replace(/^http:/, "ws:");
  }

  async function firebaseAuth(mode) {
    const key = fbKeyInput.value.trim();
    const email = emailInput.value.trim();
    const password = passInput.value;
    if (!apiBase() || !key || !email || !password) {
      authStatus.textContent = "Enter Signaling URL, Firebase Web API Key, Email, and Password.";
      return;
    }

    localStorage.setItem("airlink_api_url", apiBase());
    localStorage.setItem("airlink_fb_key", key);
    authStatus.textContent = "Authenticating...";

    const endpoint = mode === "signup" ? "accounts:signUp" : "accounts:signInWithPassword";
    const res = await fetch(`https://identitytoolkit.googleapis.com/v1/${endpoint}?key=${encodeURIComponent(key)}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true })
    });
    const data = await res.json();
    if (!res.ok) {
      authStatus.textContent = data.error?.message || "Authentication failed";
      return;
    }

    idToken = data.idToken;
    refreshToken = data.refreshToken;
    currentEmail = data.email;
    authStatus.textContent = "";
    userPill.textContent = currentEmail;
    authCard.classList.add("hidden");
    devicesSection.classList.remove("hidden");
    signoutBtn.classList.remove("hidden");

    await registerWebDevice();
    connectSignaling();
  }

  async function registerWebDevice() {
    try {
      await fetch(`${apiBase()}/api/devices/register`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${idToken}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          deviceId: controllerDeviceId,
          deviceName: "Browser Dashboard",
          role: "controller",
          platform: "web"
        })
      });
    } catch (_) {}
  }

  async function refreshFirebaseToken() {
    const key = fbKeyInput.value.trim();
    if (!key || !refreshToken) return false;
    const res = await fetch(`https://securetoken.googleapis.com/v1/token?key=${encodeURIComponent(key)}`, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: `grant_type=refresh_token&refresh_token=${encodeURIComponent(refreshToken)}`
    });
    if (!res.ok) return false;
    const data = await res.json();
    idToken = data.id_token;
    refreshToken = data.refresh_token;
    return true;
  }

  function connectSignaling() {
    shouldStayConnected = true;
    connBadge.textContent = "Connecting WSS...";
    ws = new WebSocket(wssBase());

    ws.onopen = () => {
      ws.send(JSON.stringify({
        type: "auth",
        token: idToken,
        deviceId: controllerDeviceId,
        clientType: "web",
        role: "controller",
        deviceName: "Browser Dashboard"
      }));
    };

    ws.onmessage = async (ev) => {
      const msg = JSON.parse(ev.data);
      switch (msg.type) {
        case "auth-ok":
          reconnectAttempts = 0;
          iceConfig = msg.iceConfig || iceConfig;
          connBadge.textContent = "Signaling Online";
          ws.send(JSON.stringify({ type: "list-online-peers" }));
          break;
        case "online-peers":
          renderPeers(msg.peers || []);
          break;
        case "session-accept":
          if (msg.sessionId) currentSessionId = msg.sessionId;
          await startPeerConnection(true);
          break;
        case "session-reject":
          clearTimeout(negotiationTimer);
          currentSessionId = "";
          sessionStatus.textContent = "Connection request declined by managed device.";
          break;
        case "offer":
          if (msg.sessionId && currentSessionId && msg.sessionId !== currentSessionId) break;
          if (msg.sessionId && !currentSessionId) currentSessionId = msg.sessionId;
          if (!pc) await startPeerConnection(false);
          if (makingOffer) break;
          await pc.setRemoteDescription({ type: "offer", sdp: msg.sdp });
          const ans = await pc.createAnswer();
          await pc.setLocalDescription(ans);
          ws.send(JSON.stringify({
            type: "answer",
            toDeviceId: msg.fromDeviceId,
            sessionId: currentSessionId || undefined,
            sdp: pc.localDescription?.sdp || ans.sdp
          }));
          break;
        case "answer":
          if (msg.sessionId && currentSessionId && msg.sessionId !== currentSessionId) break;
          if (pc && pc.signalingState === "have-local-offer") {
            await pc.setRemoteDescription({ type: "answer", sdp: msg.sdp });
          }
          break;
        case "ice-candidate":
          if (msg.sessionId && currentSessionId && msg.sessionId !== currentSessionId) break;
          if (pc && msg.candidate) await pc.addIceCandidate(msg.candidate);
          break;
        case "peer-offline":
          if (msg.deviceId === targetDeviceId) {
            cleanupSession("Managed device disconnected.");
          }
          ws.send(JSON.stringify({ type: "list-online-peers" }));
          break;
        case "session-revoked":
          shouldStayConnected = false;
          cleanupSession(msg.reason || "Access revoked by owner.");
          break;
        case "error":
          if (msg.code === 4401 && (await refreshFirebaseToken())) {
            await registerWebDevice();
            ws.close();
          } else {
            sessionStatus.textContent = `Error: ${msg.error}`;
          }
          break;
      }
    };

    ws.onclose = () => {
      if (!shouldStayConnected) return;
      reconnectAttempts++;
      const baseMs = Math.min(30000, 2000 * Math.pow(2, Math.min(reconnectAttempts - 1, 4)));
      const jitterMs = Math.floor(Math.random() * 1000);
      connBadge.textContent = `Reconnecting (#${reconnectAttempts})...`;
      setTimeout(() => {
        if (shouldStayConnected) connectSignaling();
      }, baseMs + jitterMs);
    };
  }

  function renderPeers(peers) {
    const managed = peers.filter((p) => p.clientType === "android" || p.role === "managed");
    if (!managed.length) {
      peersList.innerHTML = `<p class="muted">No real managed devices connected on signaling yet.</p>`;
      return;
    }
    peersList.innerHTML = "";
    managed.forEach((p) => {
      const row = document.createElement("div");
      row.className = "file-row";
      const info = document.createElement("div");
      info.innerHTML = `<div><strong>${escapeHtml(p.deviceName)}</strong></div><div class="muted">${escapeHtml(p.deviceId)} · ${escapeHtml(p.clientType)}</div>`;
      const btns = document.createElement("div");
      btns.className = "btn-group";

      const wakeBtn = document.createElement("button");
      wakeBtn.className = "btn-ghost";
      wakeBtn.textContent = "Wake (FCM)";
      wakeBtn.onclick = () => sendWake(p.deviceId);

      const connBtn = document.createElement("button");
      connBtn.className = "btn-primary";
      connBtn.textContent = "Connect";
      connBtn.onclick = () => requestSession(p.deviceId, p.deviceName);

      btns.appendChild(wakeBtn);
      btns.appendChild(connBtn);
      row.appendChild(info);
      row.appendChild(btns);
      peersList.appendChild(row);
    });
  }

  async function sendWake(peerId) {
    const res = await fetch(`${apiBase()}/api/devices/wake`, {
      method: "POST",
      headers: { Authorization: `Bearer ${idToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ fromDeviceId: controllerDeviceId, targetDeviceId: peerId })
    });
    const data = await res.json();
    pairStatus.textContent = data.note || data.error || "Wake sent.";
  }

  function requestSession(peerId, peerName) {
    targetDeviceId = peerId;
    sessionSection.classList.remove("hidden");
    sessionTitle.textContent = `Session: ${peerName}`;
    sessionStatus.textContent = "Waiting for consent on managed Android device...";

    clearTimeout(negotiationTimer);
    negotiationTimer = setTimeout(() => {
      sessionStatus.textContent = "Connection timed out (25s). Device may be asleep or blocked without TURN.";
    }, 25000);

    ws.send(JSON.stringify({ type: "session-request", toDeviceId: peerId }));
  }

  async function startPeerConnection(isInitiator) {
    if (pc) pc.close();
    const policy = iceModeSelect.value === "relay" ? "relay" : "all";
    pc = new RTCPeerConnection({
      iceServers: iceConfig.iceServers || [],
      iceTransportPolicy: policy
    });

    pc.onicecandidate = (ev) => {
      if (ev.candidate && ws && targetDeviceId) {
        ws.send(JSON.stringify({
          type: "ice-candidate",
          toDeviceId: targetDeviceId,
          sessionId: currentSessionId || undefined,
          candidate: ev.candidate
        }));
      }
    };

    pc.ontrack = (ev) => {
      const stream = (ev.streams && ev.streams[0]) ? ev.streams[0] : new MediaStream([ev.track]);
      if (activeVideoMode === "camera") {
        cameraVideo.srcObject = stream;
        camSwitchBtn.classList.remove("hidden");
        camTorchBtn.classList.remove("hidden");
        camSnapBtn.classList.remove("hidden");
        camStopBtn.classList.remove("hidden");
      } else {
        remoteVideo.srcObject = stream;
        screenReqBtn.classList.add("hidden");
        screenStopBtn.classList.remove("hidden");
      }
    };

    pc.oniceconnectionstatechange = async () => {
      const state = pc.iceConnectionState;
      if (state === "connected" || state === "completed") {
        clearTimeout(negotiationTimer);
        sessionStatus.textContent = "Encrypted WebRTC session connected.";
        await detectCandidatePath();
      } else if (state === "disconnected") {
        sessionStatus.textContent = "ICE interrupted, attempting ICE restart...";
        if (isInitiator && !makingOffer) {
          makingOffer = true;
          try {
            const offer = await pc.createOffer({ iceRestart: true });
            await pc.setLocalDescription(offer);
            ws.send(JSON.stringify({
              type: "offer",
              toDeviceId: targetDeviceId,
              sessionId: currentSessionId || undefined,
              sdp: pc.localDescription?.sdp || offer.sdp
            }));
          } finally {
            makingOffer = false;
          }
        }
      } else if (state === "failed") {
        sessionStatus.textContent = "WebRTC ICE failed. Try Force TURN Relay.";
      }
    };

    if (isInitiator) {
      controlDc = pc.createDataChannel("control", { ordered: true });
      fileDc = pc.createDataChannel("file_transfer", { ordered: true });
      wireDataChannels();

      makingOffer = true;
      try {
        const offer = await pc.createOffer({ offerToReceiveVideo: true, offerToReceiveAudio: true });
        await pc.setLocalDescription(offer);
        ws.send(JSON.stringify({
          type: "offer",
          toDeviceId: targetDeviceId,
          sessionId: currentSessionId || undefined,
          sdp: pc.localDescription?.sdp || offer.sdp
        }));
      } finally {
        makingOffer = false;
      }
    } else {
      pc.ondatachannel = (ev) => {
        if (ev.channel.label === "control") controlDc = ev.channel;
        if (ev.channel.label === "file_transfer") fileDc = ev.channel;
        wireDataChannels();
      };
    }
  }

  async function detectCandidatePath() {
    if (!pc) return;
    const stats = await pc.getStats();
    let selectedPair = null;
    stats.forEach((s) => {
      if (s.type === "transport" && s.selectedCandidatePairId) {
        selectedPair = stats.get(s.selectedCandidatePairId);
      }
    });
    if (!selectedPair) {
      stats.forEach((s) => {
        if (s.type === "candidate-pair" && s.nominated) selectedPair = s;
      });
    }
    if (selectedPair) {
      const local = stats.get(selectedPair.localCandidateId);
      const remote = stats.get(selectedPair.remoteCandidateId);
      const isRelay = local?.candidateType === "relay" || remote?.candidateType === "relay";
      icePathPill.textContent = isRelay
        ? "Path: TURN Relay"
        : `Path: Direct P2P (${local?.candidateType || "p2p"})`;
    }
  }

  function wireDataChannels() {
    if (controlDc) {
      controlDc.onopen = () => sendControl({ op: "list_files", category: activeCategory });
      controlDc.onmessage = (ev) => handleControlMessage(JSON.parse(ev.data));
    }
    if (fileDc) {
      fileDc.binaryType = "arraybuffer";
      fileDc.onmessage = (ev) => {
        if (typeof ev.data === "string") {
          handleFileText(JSON.parse(ev.data));
        } else {
          handleFileBinary(ev.data);
        }
      };
    }
  }

  function sendControl(obj) {
    if (controlDc && controlDc.readyState === "open") {
      controlDc.send(JSON.stringify(obj));
    }
  }

  function handleControlMessage(msg) {
    switch (msg.op) {
      case "files_list":
        activeCategory = msg.category || activeCategory;
        renderRemoteFiles(msg.files || []);
        break;
      case "file_deleted":
      case "file_renamed":
        sendControl({ op: "list_files", category: activeCategory });
        break;
      case "screen_view_status":
        sessionStatus.textContent = msg.reason || (msg.active ? "Screen viewing active" : "Screen viewing stopped");
        if (!msg.active) {
          remoteVideo.srcObject = null;
          screenReqBtn.classList.remove("hidden");
          screenStopBtn.classList.add("hidden");
        }
        break;
      case "camera_view_status":
        sessionStatus.textContent = msg.reason || (msg.active ? "Remote camera active" : "Remote camera stopped");
        if (!msg.active) {
          cameraVideo.srcObject = null;
          camSwitchBtn.classList.add("hidden");
          camTorchBtn.classList.add("hidden");
          camSnapBtn.classList.add("hidden");
          camStopBtn.classList.add("hidden");
        }
        break;
      case "torch_status":
        torchEnabled = Boolean(msg.enabled);
        sessionStatus.textContent = msg.error || (torchEnabled ? "Torch enabled" : "Torch disabled");
        break;
      case "notification":
        prependNotification(msg);
        break;
    }
  }

  function renderRemoteFiles(files) {
    if (!files.length) {
      remoteFilesEl.innerHTML = `<p class="muted">No files in ${escapeHtml(activeCategory)}.</p>`;
      return;
    }
    remoteFilesEl.innerHTML = "";
    files.forEach((f) => {
      const row = document.createElement("div");
      row.className = "file-row";
      row.innerHTML = `<div><div>${escapeHtml(f.name)}</div><div class="muted">${formatBytes(f.size)} · ${escapeHtml(f.mimeType)}</div></div>`;
      const btns = document.createElement("div");
      btns.className = "btn-group";

      const dl = document.createElement("button");
      dl.className = "btn-ghost";
      dl.textContent = "Download";
      dl.onclick = () => sendControl({ op: "download_file", id: f.id, transferId: crypto.randomUUID() });
      btns.appendChild(dl);

      if (activeCategory === "airlink") {
        const ren = document.createElement("button");
        ren.className = "btn-ghost";
        ren.textContent = "Rename";
        ren.onclick = () => {
          const next = prompt(`Rename '${f.name}' to:`, f.name);
          if (next && next.trim() && next.trim() !== f.name) {
            sendControl({ op: "rename_file", id: f.id, newName: next.trim(), category: activeCategory });
          }
        };
        btns.appendChild(ren);

        const del = document.createElement("button");
        del.className = "btn-ghost btn-danger";
        del.textContent = "Delete";
        del.onclick = () => {
          if (confirm(`Delete '${f.name}' from the managed phone?`)) {
            sendControl({ op: "delete_file", id: f.id, category: activeCategory });
          }
        };
        btns.appendChild(del);
      }

      row.appendChild(btns);
      remoteFilesEl.appendChild(row);
    });
  }

  async function uploadFilesWebRtc(files) {
    if (!fileDc || fileDc.readyState !== "open") {
      uploadStatus.textContent = "WebRTC file channel not open yet.";
      return;
    }
    cancelUploadRequested = false;
    for (const file of files) {
      const transferId = crypto.randomUUID();
      activeTransferId = transferId;
      const idBytes = new TextEncoder().encode(transferId);

      fileDc.send(JSON.stringify({
        op: "file_start",
        transferId,
        name: file.name,
        mimeType: file.type || "application/octet-stream",
        size: file.size,
        direction: "upload"
      }));

      progressWrap.classList.remove("hidden");
      const buf = new Uint8Array(await file.arrayBuffer());
      const shaBuf = await crypto.subtle.digest("SHA-256", buf);
      const shaHex = Array.from(new Uint8Array(shaBuf)).map((b) => b.toString(16).padStart(2, "0")).join("");

      for (let offset = 0; offset < buf.length; offset += CHUNK_SIZE) {
        if (cancelUploadRequested) {
          fileDc.send(JSON.stringify({ op: "file_cancel", transferId }));
          uploadStatus.textContent = `Cancelled ${file.name}.`;
          progressWrap.classList.add("hidden");
          activeTransferId = null;
          return;
        }
        while (fileDc.bufferedAmount > 512 * 1024) {
          await new Promise((r) => setTimeout(r, 15));
        }
        const slice = buf.subarray(offset, offset + CHUNK_SIZE);
        const frame = new Uint8Array(4 + idBytes.length + slice.length);
        new DataView(frame.buffer).setUint32(0, idBytes.length, false);
        frame.set(idBytes, 4);
        frame.set(slice, 4 + idBytes.length);
        fileDc.send(frame.buffer);

        const pct = Math.min(100, Math.round(((offset + slice.length) / Math.max(1, buf.length)) * 100));
        progressBar.style.width = `${pct}%`;
        progressLabel.textContent = `Uploading ${file.name}: ${pct}%`;
      }

      fileDc.send(JSON.stringify({ op: "file_done", transferId, bytes: buf.length, sha256: shaHex }));
      uploadStatus.textContent = `Sent ${file.name} over encrypted WebRTC.`;
      progressWrap.classList.add("hidden");
      activeTransferId = null;
    }
    setTimeout(() => sendControl({ op: "list_files", category: activeCategory }), 500);
  }

  function handleFileText(msg) {
    if (msg.op === "file_start") {
      activeTransferId = msg.transferId;
      incomingTransfers.set(msg.transferId, {
        name: msg.name,
        mimeType: msg.mimeType || "application/octet-stream",
        expectedSize: msg.size || 0,
        received: 0,
        chunks: []
      });
      progressWrap.classList.remove("hidden");
      progressLabel.textContent = `Downloading ${msg.name}...`;
    } else if (msg.op === "file_done") {
      const entry = incomingTransfers.get(msg.transferId);
      incomingTransfers.delete(msg.transferId);
      progressWrap.classList.add("hidden");
      activeTransferId = null;
      if (!entry) return;
      const blob = new Blob(entry.chunks, { type: entry.mimeType });
      const a = document.createElement("a");
      a.href = URL.createObjectURL(blob);
      a.download = entry.name;
      a.click();
      sessionStatus.textContent = `Downloaded ${entry.name}`;
    } else if (msg.op === "file_cancel") {
      incomingTransfers.delete(msg.transferId);
      progressWrap.classList.add("hidden");
      activeTransferId = null;
      sessionStatus.textContent = "Transfer cancelled.";
    }
  }

  function handleFileBinary(arrayBuffer) {
    const view = new DataView(arrayBuffer);
    if (arrayBuffer.byteLength < 4) return;
    const idLen = view.getUint32(0, false);
    if (idLen <= 0 || idLen > arrayBuffer.byteLength - 4) return;
    const transferId = new TextDecoder().decode(new Uint8Array(arrayBuffer, 4, idLen));
    const entry = incomingTransfers.get(transferId);
    if (!entry) return;
    const chunk = new Uint8Array(arrayBuffer, 4 + idLen);
    entry.chunks.push(chunk);
    entry.received += chunk.byteLength;
    if (entry.expectedSize > 0) {
      const pct = Math.min(100, Math.round((entry.received / entry.expectedSize) * 100));
      progressBar.style.width = `${pct}%`;
      progressLabel.textContent = `Downloading ${entry.name}: ${pct}%`;
    }
  }

  function prependNotification(n) {
    const empty = remoteNotifsEl.querySelector(".muted");
    if (empty) empty.remove();
    const div = document.createElement("div");
    div.className = "notif-item";
    div.innerHTML = `<strong>${escapeHtml(n.app)} — ${escapeHtml(n.title)}</strong><div class="muted">${escapeHtml(n.text)}</div>`;
    remoteNotifsEl.prepend(div);
  }

  function cleanupSession(reason) {
    clearTimeout(negotiationTimer);
    makingOffer = false;
    currentSessionId = "";
    if (pc) pc.close();
    pc = null;
    controlDc = null;
    fileDc = null;
    targetDeviceId = "";
    remoteVideo.srcObject = null;
    cameraVideo.srcObject = null;
    icePathPill.textContent = "Path: --";
    sessionStatus.textContent = reason;
    progressWrap.classList.add("hidden");
    screenReqBtn.classList.remove("hidden");
    screenStopBtn.classList.add("hidden");
    camSwitchBtn.classList.add("hidden");
    camTorchBtn.classList.add("hidden");
    camSnapBtn.classList.add("hidden");
    camStopBtn.classList.add("hidden");
  }

  function formatBytes(bytes) {
    if (!bytes) return "0 B";
    const u = ["B", "KB", "MB", "GB"];
    let i = 0;
    let v = bytes;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return `${v.toFixed(1)} ${u[i]}`;
  }

  function escapeHtml(str) {
    return String(str || "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" }[c]));
  }

  // Event wiring
  document.getElementById("signin-btn").onclick = () => firebaseAuth("signin");
  document.getElementById("signup-btn").onclick = () => firebaseAuth("signup");
  signoutBtn.onclick = () => {
    shouldStayConnected = false;
    if (ws) ws.close();
    cleanupSession("Signed out.");
    idToken = "";
    authCard.classList.remove("hidden");
    devicesSection.classList.add("hidden");
    sessionSection.classList.add("hidden");
    signoutBtn.classList.add("hidden");
    userPill.textContent = "Not signed in";
    connBadge.textContent = "Offline";
  };

  document.getElementById("claim-btn").onclick = async () => {
    const code = pairCodeInput.value.trim();
    if (!code) return;
    const res = await fetch(`${apiBase()}/api/pairing/claim`, {
      method: "POST",
      headers: { Authorization: `Bearer ${idToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ code, controllerDeviceId, clientType: "web" })
    });
    const data = await res.json();
    pairStatus.textContent = res.ok
      ? `Paired with ${data.grant?.managedDeviceName || "device"}`
      : data.error || "Pairing failed";
    if (res.ok && ws) ws.send(JSON.stringify({ type: "list-online-peers" }));
  };

  document.getElementById("revoke-btn").onclick = async () => {
    if (!targetDeviceId || !confirm(`Revoke access for ${targetDeviceId}?`)) return;
    await fetch(`${apiBase()}/api/pairing/revoke`, {
      method: "POST",
      headers: { Authorization: `Bearer ${idToken}`, "Content-Type": "application/json" },
      body: JSON.stringify({ targetDeviceId })
    });
    cleanupSession("Device revoked.");
    sessionSection.classList.add("hidden");
  };

  document.getElementById("refresh-peers-btn").onclick = () => {
    if (ws) ws.send(JSON.stringify({ type: "list-online-peers" }));
  };
  document.getElementById("refresh-files-btn").onclick = () => sendControl({ op: "list_files", category: activeCategory });
  document.getElementById("cancel-transfer-btn").onclick = () => {
    cancelUploadRequested = true;
    if (activeTransferId && fileDc && fileDc.readyState === "open") {
      fileDc.send(JSON.stringify({ op: "file_cancel", transferId: activeTransferId }));
    }
  };

  document.querySelectorAll(".file-cat").forEach((btn) => {
    btn.onclick = () => {
      activeCategory = btn.dataset.cat;
      document.querySelectorAll(".file-cat").forEach((b) => b.classList.toggle("active", b === btn));
      sendControl({ op: "list_files", category: activeCategory });
    };
  });

  // Screen & Assistance controls
  screenReqBtn.onclick = () => {
    activeVideoMode = "screen";
    sendControl({ op: "request_screen_view" });
  };
  screenStopBtn.onclick = () => sendControl({ op: "stop_screen_view" });
  document.getElementById("screen-quality").onchange = (e) => {
    sendControl({ op: "screen_quality", preset: e.target.value });
  };
  remoteVideo.onclick = (ev) => {
    const rect = remoteVideo.getBoundingClientRect();
    const x = Math.max(0, Math.min(1, (ev.clientX - rect.left) / Math.max(1, rect.width)));
    const y = Math.max(0, Math.min(1, (ev.clientY - rect.top) / Math.max(1, rect.height)));
    const note = document.getElementById("assist-note").value.trim() || "Please check highlighted area";
    sendControl({ op: "assist_pointer", x, y, label: note });
    sessionStatus.textContent = `Sent guidance marker (${Math.round(x * 100)}%, ${Math.round(y * 100)}%)`;
  };
  document.getElementById("assist-wifi-btn").onclick = () => {
    sendControl({
      op: "assist_pointer",
      x: 0.5,
      y: 0.5,
      label: document.getElementById("assist-note").value.trim() || "Please open Wi-Fi Settings",
      actionType: "open_wifi"
    });
  };
  document.getElementById("assist-app-btn").onclick = () => {
    sendControl({
      op: "assist_pointer",
      x: 0.5,
      y: 0.5,
      label: document.getElementById("assist-note").value.trim() || "Please verify AirLink permissions",
      actionType: "open_app_settings"
    });
  };

  // Authorized Camera controls
  document.getElementById("cam-rear-btn").onclick = () => {
    activeVideoMode = "camera";
    sendControl({
      op: "request_camera_view",
      front: false,
      includeAudio: document.getElementById("cam-audio").checked,
      resolution: document.getElementById("cam-res").value
    });
  };
  document.getElementById("cam-front-btn").onclick = () => {
    activeVideoMode = "camera";
    sendControl({
      op: "request_camera_view",
      front: true,
      includeAudio: document.getElementById("cam-audio").checked,
      resolution: document.getElementById("cam-res").value
    });
  };
  camSwitchBtn.onclick = () => sendControl({ op: "switch_camera" });
  camTorchBtn.onclick = () => sendControl({ op: "toggle_torch", enabled: !torchEnabled });
  camSnapBtn.onclick = () => {
    if (!cameraVideo.videoWidth || !cameraVideo.videoHeight) return;
    const canvas = document.createElement("canvas");
    canvas.width = cameraVideo.videoWidth;
    canvas.height = cameraVideo.videoHeight;
    canvas.getContext("2d").drawImage(cameraVideo, 0, 0);
    const a = document.createElement("a");
    a.href = canvas.toDataURL("image/png");
    a.download = `AirLink_Remote_Cam_${Date.now()}.png`;
    a.click();
  };
  camStopBtn.onclick = () => sendControl({ op: "stop_camera_view" });
  document.getElementById("cam-res").onchange = (e) => {
    sendControl({ op: "camera_quality", resolution: e.target.value });
  };

  document.getElementById("disconnect-btn").onclick = () => {
    if (ws && targetDeviceId) {
      ws.send(JSON.stringify({
        type: "bye",
        toDeviceId: targetDeviceId,
        sessionId: currentSessionId || undefined
      }));
    }
    cleanupSession("Disconnected.");
    sessionSection.classList.add("hidden");
  };
  document.getElementById("fullscreen-btn").onclick = () => {
    if (remoteVideo.requestFullscreen) remoteVideo.requestFullscreen();
  };

  document.getElementById("file-input").onchange = (e) => uploadFilesWebRtc(e.target.files);
  const dropZone = document.getElementById("drop-zone");
  dropZone.ondragover = (e) => { e.preventDefault(); dropZone.classList.add("dragover"); };
  dropZone.ondragleave = () => dropZone.classList.remove("dragover");
  dropZone.ondrop = (e) => {
    e.preventDefault();
    dropZone.classList.remove("dragover");
    uploadFilesWebRtc(e.dataTransfer.files);
  };

  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.onclick = () => {
      const tab = btn.dataset.tab;
      document.querySelectorAll(".tab-btn").forEach((b) => b.classList.toggle("active", b === btn));
      document.querySelectorAll(".tab-panel").forEach((p) => p.classList.toggle("active", p.id === `tab-${tab}`));
    };
  });
})();
