(() => {
  const params = new URLSearchParams(window.location.search);
  let activePin = params.get("pin") || sessionStorage.getItem("airlink_pin") || "";
  let activeMediaType = "image";
  let cachedApps = [];

  const pinGate = document.getElementById("pin-gate");
  const dashboard = document.getElementById("dashboard");
  const pinInput = document.getElementById("pin-input");
  const pinSubmit = document.getElementById("pin-submit");
  const pinError = document.getElementById("pin-error");

  const deviceNameEl = document.getElementById("device-name");
  const proBadge = document.getElementById("pro-badge");
  const batteryPill = document.getElementById("battery-pill");
  const storagePill = document.getElementById("storage-pill");
  const mirrorPill = document.getElementById("mirror-pill");
  const camPill = document.getElementById("cam-pill");

  const camAudioToggle = document.getElementById("cam-audio-toggle");
  const camRearBtn = document.getElementById("cam-rear-btn");
  const camFrontBtn = document.getElementById("cam-front-btn");
  const camMicOnlyBtn = document.getElementById("cam-mic-only-btn");
  const camSwitchBtn = document.getElementById("cam-switch-btn");
  const camTorchBtn = document.getElementById("cam-torch-btn");
  const camMicBtn = document.getElementById("cam-mic-btn");
  const camSnapBtn = document.getElementById("cam-snap-btn");
  const camFullscreenBtn = document.getElementById("cam-fullscreen-btn");
  const camStopBtn = document.getElementById("cam-stop-btn");
  const camHint = document.getElementById("cam-hint");
  const camImg = document.getElementById("camera-img");
  const camAudioEl = document.getElementById("camera-audio");
  let notificationSyncSupported = true;
  let currentCamState = { active: false, front: false, audioEnabled: false, torchOn: false };

  const dropZone = document.getElementById("drop-zone");
  const fileInput = document.getElementById("file-input");
  const progressWrap = document.getElementById("progress-wrap");
  const progressBar = document.getElementById("progress-bar");
  const uploadStatus = document.getElementById("upload-status");
  const fileList = document.getElementById("file-list");
  const mediaGrid = document.getElementById("media-grid");
  const appList = document.getElementById("app-list");
  const appSearch = document.getElementById("app-search");
  const notifList = document.getElementById("notif-list");
  const clipBox = document.getElementById("clip-box");
  const clipStatus = document.getElementById("clip-status");
  const mirrorImg = document.getElementById("mirror-img");
  const mirrorHint = document.getElementById("mirror-hint");

  function authHeaders() {
    return { "X-AirLink-Pin": activePin };
  }

  async function apiFetch(url, options = {}) {
    const res = await fetch(url, {
      ...options,
      headers: { ...(options.headers || {}), ...authHeaders() }
    });
    if (res.status === 401) {
      sessionStorage.removeItem("airlink_pin");
      showPinGate("Invalid PIN. Check your phone screen.");
      throw new Error("Unauthorized");
    }
    return res;
  }

  function showPinGate(msg = "") {
    pinGate.classList.remove("hidden");
    dashboard.classList.add("hidden");
    pinError.textContent = msg;
  }

  function showDashboard() {
    pinGate.classList.add("hidden");
    dashboard.classList.remove("hidden");
  }

  function formatBytes(bytes) {
    if (!bytes) return "0 B";
    const units = ["B", "KB", "MB", "GB"];
    let i = 0;
    let val = bytes;
    while (val >= 1024 && i < units.length - 1) {
      val /= 1024;
      i++;
    }
    return `${val.toFixed(1)} ${units[i]}`;
  }

  async function loadStatus() {
    const res = await apiFetch("/api/status");
    const data = await res.json();
    deviceNameEl.textContent = `${data.model} (Android ${data.androidVersion})`;
    batteryPill.textContent = `Battery: ${data.batteryPercent}%`;
    storagePill.textContent = `Free: ${formatBytes(data.freeBytes)}`;
    mirrorPill.textContent = data.isScreenMirroring ? "Mirror: Live" : "Mirror: Off";
    notificationSyncSupported = data.notificationSyncSupported !== false;
    updateCameraUi({
      active: Boolean(data.isCameraActive),
      front: Boolean(data.isCameraFront),
      audioEnabled: Boolean(data.isCameraAudioEnabled),
      micOnly: Boolean(data.isMicOnlyActive),
      torchOn: Boolean(data.isTorchOn),
      error: data.cameraError || ""
    });
    proBadge.classList.toggle("hidden", !data.isPro);
  }

  function updateCameraUi(cam) {
    currentCamState = cam;
    const anyAudio = cam.audioEnabled || cam.micOnly;
    camPill.textContent = cam.active
      ? `Camera: ${cam.front ? "Front" : "Rear"}`
      : (cam.micOnly ? "Audio: Live" : "Camera: Off");
    camRearBtn.classList.toggle("hidden", cam.active || cam.micOnly);
    camFrontBtn.classList.toggle("hidden", cam.active || cam.micOnly);
    camMicOnlyBtn.classList.toggle("hidden", cam.active || cam.micOnly);
    camSwitchBtn.classList.toggle("hidden", !cam.active);
    camTorchBtn.classList.toggle("hidden", !cam.active || cam.front);
    camTorchBtn.textContent = cam.torchOn ? "Flash Off" : "Flashlight";
    camMicBtn.classList.toggle("hidden", !cam.active);
    camMicBtn.textContent = cam.audioEnabled ? "Mic: ON" : "Mic: OFF";
    camSnapBtn.classList.toggle("hidden", !cam.active);
    camFullscreenBtn.classList.toggle("hidden", !cam.active);
    camStopBtn.classList.toggle("hidden", !cam.active && !cam.micOnly);

    if (cam.active) {
      const targetSrc = `/api/camera/stream?pin=${encodeURIComponent(activePin)}`;
      if (!camImg.dataset.streamActive) {
        camImg.src = `${targetSrc}&t=${Date.now()}`;
        camImg.dataset.streamActive = "1";
      }
      camImg.classList.remove("hidden");
    } else {
      camImg.removeAttribute("src");
      delete camImg.dataset.streamActive;
      camImg.classList.add("hidden");
    }

    if (anyAudio) {
      if (!camAudioEl.dataset.streamActive) {
        camAudioEl.src = `/api/audio/stream?pin=${encodeURIComponent(activePin)}&t=${Date.now()}`;
        camAudioEl.dataset.streamActive = "1";
        camAudioEl.play().catch(() => {});
      }
      camAudioEl.classList.remove("hidden");
    } else {
      camAudioEl.pause();
      camAudioEl.removeAttribute("src");
      delete camAudioEl.dataset.streamActive;
      camAudioEl.classList.add("hidden");
    }

    camHint.textContent = cam.active
      ? `Streaming ${cam.front ? "Front" : "Rear"} Camera${cam.audioEnabled ? " + Microphone" : ""}...`
      : (cam.micOnly
          ? "Streaming One-Way Microphone Audio..."
          : (cam.error || "Click Start Rear Camera, Start Front Camera, or One-Way Audio."));
  }

  async function refreshCameraStatus(reconnectStream = false) {
    const res = await apiFetch("/api/camera/status");
    const cam = await res.json();
    if (reconnectStream) {
      delete camImg.dataset.streamActive;
      delete camAudioEl.dataset.streamActive;
    }
    updateCameraUi(cam);
  }

  async function startCamera(front) {
    camHint.textContent = `Starting ${front ? "Front" : "Rear"} Camera...`;
    const res = await apiFetch("/api/camera/start", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ front, audio: camAudioToggle.checked })
    });
    const data = await res.json();
    if (!data.ok) {
      camHint.textContent = data.error || "Could not start camera.";
      return;
    }
    setTimeout(() => refreshCameraStatus(true), 450);
  }

  async function loadFiles() {
    const res = await apiFetch("/api/files");
    const files = await res.json();
    if (!files.length) {
      fileList.innerHTML = `<p class="muted">No files in AirLink folder yet.</p>`;
      return;
    }
    fileList.innerHTML = "";
    files.forEach((f) => {
      const row = document.createElement("div");
      row.className = "file-row";
      const info = document.createElement("div");
      const nameEl = document.createElement("div");
      nameEl.textContent = f.name;
      const metaEl = document.createElement("div");
      metaEl.className = "file-meta";
      metaEl.textContent = formatBytes(f.size);
      info.appendChild(nameEl);
      info.appendChild(metaEl);

      const actions = document.createElement("div");
      actions.className = "btn-group";

      const dl = document.createElement("a");
      dl.className = "btn-ghost";
      dl.textContent = "Download";
      dl.href = `/api/download?id=${encodeURIComponent(f.id)}&pin=${encodeURIComponent(activePin)}`;
      dl.download = f.name;

      const del = document.createElement("button");
      del.className = "btn-ghost btn-danger";
      del.textContent = "Delete";
      del.addEventListener("click", async () => {
        await apiFetch(`/api/files?id=${encodeURIComponent(f.id)}`, { method: "DELETE" });
        loadFiles();
      });

      actions.appendChild(dl);
      actions.appendChild(del);
      row.appendChild(info);
      row.appendChild(actions);
      fileList.appendChild(row);
    });
  }

  function uploadSingleFile(file) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const form = new FormData();
      form.append("file", file);

      xhr.open("POST", "/api/upload");
      xhr.setRequestHeader("X-AirLink-Pin", activePin);

      xhr.upload.onprogress = (ev) => {
        if (ev.lengthComputable) {
          const pct = Math.round((ev.loaded / ev.total) * 100);
          progressBar.style.width = `${pct}%`;
          uploadStatus.textContent = `Uploading ${file.name} (${pct}%)...`;
        }
      };

      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) resolve();
        else reject(new Error(`HTTP ${xhr.status}`));
      };
      xhr.onerror = () => reject(new Error("Network error"));
      xhr.send(form);
    });
  }

  async function uploadFiles(files) {
    if (!files || !files.length) return;
    progressWrap.classList.remove("hidden");
    try {
      for (const file of files) {
        progressBar.style.width = "0%";
        await uploadSingleFile(file);
      }
      uploadStatus.textContent = `Uploaded ${files.length} file(s) to Downloads/AirLink.`;
      await loadFiles();
    } catch (err) {
      uploadStatus.textContent = `Upload failed: ${err.message}`;
    } finally {
      setTimeout(() => progressWrap.classList.add("hidden"), 1200);
    }
  }

  async function loadMedia(type = activeMediaType) {
    activeMediaType = type;
    mediaGrid.innerHTML = `<p class="muted">Loading ${type}s...</p>`;
    const res = await apiFetch(`/api/media?type=${encodeURIComponent(type)}`);
    const items = await res.json();
    if (!items.length) {
      mediaGrid.innerHTML = `<p class="muted">No ${type}s found or media permission not granted on phone.</p>`;
      return;
    }
    mediaGrid.innerHTML = "";
    items.forEach((m) => {
      const tile = document.createElement("div");
      tile.className = "media-tile";

      if (type === "image" || type === "video") {
        const img = document.createElement("img");
        img.className = "media-thumb";
        img.loading = "lazy";
        img.alt = m.name;
        img.src = `/api/media/thumb?type=${encodeURIComponent(type)}&id=${m.id}&pin=${encodeURIComponent(activePin)}`;
        tile.appendChild(img);
      }

      const cap = document.createElement("div");
      cap.className = "media-caption";
      const name = document.createElement("span");
      name.className = "media-name";
      name.textContent = m.name;
      name.title = m.name;

      const dl = document.createElement("a");
      dl.className = "btn-ghost";
      dl.textContent = "Save";
      dl.href = `/api/media/download?type=${encodeURIComponent(type)}&id=${m.id}&pin=${encodeURIComponent(activePin)}`;
      dl.download = m.name;

      cap.appendChild(name);
      cap.appendChild(dl);
      tile.appendChild(cap);
      mediaGrid.appendChild(tile);
    });
  }

  async function loadApps() {
    const res = await apiFetch("/api/apps");
    cachedApps = await res.json();
    renderApps();
  }

  function renderApps() {
    const q = appSearch.value.trim().toLowerCase();
    const filtered = cachedApps.filter((a) =>
      a.appName.toLowerCase().includes(q) || a.packageName.toLowerCase().includes(q)
    );
    if (!filtered.length) {
      appList.innerHTML = `<p class="muted">No matching apps found.</p>`;
      return;
    }
    appList.innerHTML = "";
    filtered.forEach((app) => {
      const row = document.createElement("div");
      row.className = "file-row";
      const info = document.createElement("div");
      const title = document.createElement("div");
      title.textContent = `${app.appName} (v${app.versionName})`;
      const meta = document.createElement("div");
      meta.className = "file-meta";
      meta.textContent = `${app.packageName} · ${formatBytes(app.apkSizeBytes)}`;
      info.appendChild(title);
      info.appendChild(meta);

      const dl = document.createElement("a");
      dl.className = "btn-ghost";
      dl.textContent = "Export APK";
      dl.href = `/api/apps/download?package=${encodeURIComponent(app.packageName)}&pin=${encodeURIComponent(activePin)}`;

      row.appendChild(info);
      row.appendChild(dl);
      appList.appendChild(row);
    });
  }

  async function loadNotifications() {
    const res = await apiFetch("/api/notifications");
    const items = await res.json();
    if (!items.length) {
      notifList.innerHTML = notificationSyncSupported
        ? `<p class="muted">No recent notifications.</p>`
        : `<p class="muted">Notification sync is unavailable on Sideload APKs (Play Protect restriction). Install the Play variant to mirror notifications.</p>`;
      return;
    }
    notifList.innerHTML = "";
    items.forEach((n) => {
      const item = document.createElement("div");
      item.className = "notif-item";
      const wrap = document.createElement("div");
      const title = document.createElement("div");
      title.className = "notif-title";
      title.textContent = `${n.app} — ${n.title}`;
      const body = document.createElement("div");
      body.className = "notif-body";
      body.textContent = n.text;
      wrap.appendChild(title);
      wrap.appendChild(body);
      item.appendChild(wrap);
      notifList.appendChild(item);
    });
  }

  async function pullClipboard() {
    const res = await apiFetch("/api/clipboard");
    const data = await res.json();
    clipBox.value = data.text || "";
    clipStatus.textContent = "Pulled latest clipboard.";
  }

  async function pushClipboard() {
    await apiFetch("/api/clipboard", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: clipBox.value })
    });
    clipStatus.textContent = "Sent to phone clipboard!";
  }

  function connectMirrorStream() {
    mirrorImg.src = `/api/screen/stream?pin=${encodeURIComponent(activePin)}&t=${Date.now()}`;
    mirrorImg.classList.remove("hidden");
    mirrorHint.textContent = "Streaming live from Android device...";
    mirrorImg.onerror = () => {
      mirrorImg.classList.add("hidden");
      mirrorHint.textContent = "Stream unavailable. Enable 'Start Screen Mirror' on your phone first.";
    };
  }

  // Tab switching
  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      const tab = btn.dataset.tab;
      document.querySelectorAll(".tab-btn").forEach((b) => b.classList.toggle("active", b === btn));
      document.querySelectorAll(".tab-panel").forEach((p) => {
        p.classList.toggle("active", p.id === `tab-${tab}`);
      });
      if (tab === "media") loadMedia(activeMediaType);
      if (tab === "camera") refreshCameraStatus(false);
      if (tab === "apps" && !cachedApps.length) loadApps();
      if (tab === "sync") loadNotifications();
    });
  });

  document.querySelectorAll(".media-filter").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".media-filter").forEach((b) => b.classList.toggle("active", b === btn));
      loadMedia(btn.dataset.type);
    });
  });

  async function connect() {
    try {
      await loadStatus();
      sessionStorage.setItem("airlink_pin", activePin);
      showDashboard();
      await Promise.all([loadFiles(), loadNotifications()]);
    } catch {
      // handled in apiFetch
    }
  }

  pinSubmit.addEventListener("click", () => {
    activePin = pinInput.value.trim();
    connect();
  });
  pinInput.addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      activePin = pinInput.value.trim();
      connect();
    }
  });

  fileInput.addEventListener("change", (e) => uploadFiles(e.target.files));
  dropZone.addEventListener("dragover", (e) => {
    e.preventDefault();
    dropZone.classList.add("dragover");
  });
  dropZone.addEventListener("dragleave", () => dropZone.classList.remove("dragover"));
  dropZone.addEventListener("drop", (e) => {
    e.preventDefault();
    dropZone.classList.remove("dragover");
    uploadFiles(e.dataTransfer.files);
  });

  document.getElementById("refresh-files").addEventListener("click", loadFiles);
  document.getElementById("zip-all-btn").addEventListener("click", async () => {
    const res = await apiFetch("/api/files/zip");
    if (res.status === 402) {
      alert("Batch ZIP download is an AirLink Pro feature! Enable Pro (or Debug Pro mode in the app) to test it.");
      return;
    }
    const blob = await res.blob();
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = "AirLink_Files.zip";
    a.click();
  });

  document.getElementById("refresh-media").addEventListener("click", () => loadMedia(activeMediaType));
  document.getElementById("refresh-apps").addEventListener("click", loadApps);
  appSearch.addEventListener("input", renderApps);

  document.getElementById("refresh-notifs").addEventListener("click", loadNotifications);
  document.getElementById("clear-notifs").addEventListener("click", async () => {
    await apiFetch("/api/notifications", { method: "DELETE" });
    loadNotifications();
  });

  document.getElementById("pull-clip-btn").addEventListener("click", pullClipboard);
  document.getElementById("push-clip-btn").addEventListener("click", pushClipboard);

  document.getElementById("mirror-connect-btn").addEventListener("click", connectMirrorStream);
  document.getElementById("mirror-fullscreen-btn").addEventListener("click", () => {
    if (mirrorImg.requestFullscreen) mirrorImg.requestFullscreen();
  });

  camRearBtn.addEventListener("click", () => startCamera(false));
  camFrontBtn.addEventListener("click", () => startCamera(true));
  camMicOnlyBtn.addEventListener("click", async () => {
    camHint.textContent = "Starting One-Way Microphone...";
    const res = await apiFetch("/api/audio/start", { method: "POST" });
    const data = await res.json();
    if (!data.ok) {
      camHint.textContent = data.error || "Microphone unavailable.";
      return;
    }
    setTimeout(() => refreshCameraStatus(true), 450);
  });
  camSwitchBtn.addEventListener("click", async () => {
    await apiFetch("/api/camera/switch", { method: "POST" });
    setTimeout(() => refreshCameraStatus(true), 400);
  });
  camTorchBtn.addEventListener("click", async () => {
    await apiFetch(`/api/camera/torch?enabled=${!currentCamState.torchOn}`, { method: "POST" });
    setTimeout(() => refreshCameraStatus(false), 200);
  });
  camMicBtn.addEventListener("click", async () => {
    await apiFetch(`/api/camera/audio?enabled=${!currentCamState.audioEnabled}`, { method: "POST" });
    setTimeout(() => refreshCameraStatus(false), 250);
  });
  camSnapBtn.addEventListener("click", () => {
    const a = document.createElement("a");
    a.href = `/api/camera/snapshot?pin=${encodeURIComponent(activePin)}&t=${Date.now()}`;
    a.download = `AirLink_Camera_${Date.now()}.jpg`;
    a.click();
  });
  camFullscreenBtn.addEventListener("click", () => {
    if (camImg.requestFullscreen) camImg.requestFullscreen();
  });
  camStopBtn.addEventListener("click", async () => {
    await apiFetch("/api/camera/stop", { method: "POST" });
    await refreshCameraStatus(false);
  });

  if (activePin) {
    connect();
  } else {
    showPinGate();
  }
})();
