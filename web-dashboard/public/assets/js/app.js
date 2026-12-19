const API_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
const WS_BASE_URL = API_BASE_URL.replace(/^http/, "ws");
const FIREBASE_DB_URL = "https://android-remote-control-history-default-rtdb.firebaseio.com";
const urlParams = new URLSearchParams(window.location.search);

let DEVICE_ID = (urlParams.get("device") || localStorage.getItem("nexus_device_id") || "ANDROID_AGENT_01").trim();
let ACTIVE_USER = (urlParams.get("user") || localStorage.getItem("nexus_gmail_user") || "").trim().toLowerCase();

let frameTimestamps = [];
let touchEnabled = true;
let viewerWs = null;
let wsConnected = false;
let reconnectTimer = null;

function gmailToKey(email) {
    return email.trim().toLowerCase().replace(/[^a-z0-9_-]/g, "_");
}

function getRoomKey() {
    return ACTIVE_USER ? `${gmailToKey(ACTIVE_USER)}__${DEVICE_ID}` : DEVICE_ID;
}

function appendLogLine(text, colorClass = "text-emerald-400") {
    ["terminal-output", "live-event-log"].forEach(id => {
        const box = document.getElementById(id);
        if (!box) return;
        const line = document.createElement("div");
        line.className = colorClass;
        line.innerText = text;
        box.appendChild(line);
        box.scrollTop = box.scrollHeight;
    });
}

function syncSessionUI() {
    const gmailBadge = document.getElementById("gmail-user-badge");
    const deviceBadge = document.getElementById("device-id-badge");
    const sideDev = document.getElementById("sidebar-device-label");
    const sideUser = document.getElementById("sidebar-user-label");
    const loginLink = document.getElementById("header-login-link");
    const logoutBtn = document.getElementById("header-logout-btn");
    const dlBtn = document.getElementById("header-download-apk");
    const ownerNote = document.getElementById("devices-owner-note");

    if (gmailBadge) gmailBadge.innerText = ACTIVE_USER || "Guest";
    if (deviceBadge) deviceBadge.innerText = DEVICE_ID;
    if (sideDev) sideDev.innerText = DEVICE_ID;
    if (sideUser) sideUser.innerText = ACTIVE_USER || "Guest Mode";

    if (ACTIVE_USER) {
        if (loginLink) loginLink.classList.add("hidden");
        if (logoutBtn) logoutBtn.classList.remove("hidden");
        if (dlBtn) dlBtn.classList.remove("hidden");
        if (ownerNote) ownerNote.innerText = `Devices owned by ${ACTIVE_USER}`;
    } else {
        if (loginLink) loginLink.classList.remove("hidden");
        if (logoutBtn) logoutBtn.classList.add("hidden");
        if (dlBtn) dlBtn.classList.add("hidden");
        if (ownerNote) ownerNote.innerText = "Sign in with Gmail to unlock APK download and sync devices.";
    }
}

function logoutUser() {
    ACTIVE_USER = "";
    localStorage.removeItem("nexus_gmail_user");
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.delete("user");
    window.history.replaceState({}, "", nextUrl.toString());
    syncSessionUI();
    reconnectViewerWebSocket();
    pollDeviceStatus();
    loadUserDevices();
}

function switchSection(sectionName) {
    ["live", "devices", "tools", "setup"].forEach(name => {
        const sec = document.getElementById(`section-${name}`);
        const btn = document.getElementById(`nav-${name}`);
        if (sec) sec.classList.toggle("hidden", name !== sectionName);
        if (btn) {
            if (name === sectionName) {
                btn.className = "w-full px-3 py-2.5 rounded-lg bg-cyan-950/70 text-cyan-300 border border-cyan-800/70 font-bold flex items-center gap-2.5 text-left whitespace-nowrap";
            } else {
                btn.className = "w-full px-3 py-2.5 rounded-lg text-slate-400 hover:text-slate-100 hover:bg-slate-800/60 font-semibold flex items-center gap-2.5 text-left whitespace-nowrap transition";
            }
        }
    });
    if (sectionName === "devices") {
        loadUserDevices();
    }
}

async function loadUserDevices() {
    const tbody = document.getElementById("user-devices-tbody");
    if (!tbody) return;
    if (!ACTIVE_USER) {
        tbody.innerHTML = `<tr><td colspan="3" class="p-4 text-center text-slate-400">Guest mode active. <a href="login.html" class="text-cyan-400 underline">Sign in with Gmail</a> to manage your devices.</td></tr>`;
        return;
    }
    const key = gmailToKey(ACTIVE_USER);
    try {
        const res = await fetch(`${FIREBASE_DB_URL}/users/${key}/devices.json`, { cache: "no-store" });
        const data = await res.json();
        const entries = data && typeof data === "object" ? Object.entries(data) : [];
        if (entries.length === 0) {
            tbody.innerHTML = `<tr><td colspan="3" class="p-4 text-center text-slate-500">No devices added yet for ${ACTIVE_USER}.</td></tr>`;
            return;
        }
        tbody.innerHTML = entries.map(([devId, info]) => {
            const label = (info && info.label) ? info.label : devId;
            const activeMark = devId === DEVICE_ID ? ' <span class="text-emerald-400 text-[10px]">(ACTIVE)</span>' : '';
            return `
                <tr>
                    <td class="p-3 font-bold text-cyan-400">${devId}${activeMark}</td>
                    <td class="p-3 text-slate-300">${label}</td>
                    <td class="p-3 text-right space-x-2">
                        <button type="button" onclick="selectActiveDevice('${devId}')" class="px-2.5 py-1 rounded bg-emerald-950 text-emerald-300 border border-emerald-700 hover:bg-emerald-900">Select</button>
                        <button type="button" onclick="deleteUserDevice('${devId}')" class="px-2.5 py-1 rounded bg-rose-950 text-rose-300 border border-rose-800 hover:bg-rose-900">Delete</button>
                    </td>
                </tr>
            `;
        }).join("");
    } catch (err) {
        tbody.innerHTML = `<tr><td colspan="3" class="p-4 text-center text-rose-400">Failed to load devices: ${err.message}</td></tr>`;
    }
}

async function addUserDevice(e) {
    e.preventDefault();
    if (!ACTIVE_USER) {
        window.location.href = "login.html";
        return;
    }
    const idInput = document.getElementById("new-device-id");
    const lblInput = document.getElementById("new-device-label");
    const devId = (idInput ? idInput.value : "").trim().replace(/[^A-Za-z0-9_-]/g, "_");
    const label = (lblInput ? lblInput.value : "").trim() || devId;
    if (!devId) return;

    const key = gmailToKey(ACTIVE_USER);
    await fetch(`${FIREBASE_DB_URL}/users/${key}/devices/${encodeURIComponent(devId)}.json`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            device_id: devId,
            owner_gmail: ACTIVE_USER,
            label,
            created_at: new Date().toISOString()
        })
    });
    if (idInput) idInput.value = "";
    if (lblInput) lblInput.value = "";
    selectActiveDevice(devId);
}

async function deleteUserDevice(devId) {
    if (!ACTIVE_USER) return;
    const key = gmailToKey(ACTIVE_USER);
    await fetch(`${FIREBASE_DB_URL}/users/${key}/devices/${encodeURIComponent(devId)}.json`, {
        method: "DELETE"
    });
    loadUserDevices();
}

function selectActiveDevice(devId) {
    DEVICE_ID = devId;
    localStorage.setItem("nexus_device_id", DEVICE_ID);
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.set("device", DEVICE_ID);
    if (ACTIVE_USER) nextUrl.searchParams.set("user", ACTIVE_USER);
    window.history.replaceState({}, "", nextUrl.toString());
    syncSessionUI();
    reconnectViewerWebSocket();
    pollDeviceStatus();
    loadUserDevices();
    switchSection("live");
}

function applyTouchButtonState() {
    const btn = document.getElementById("touch-toggle-btn");
    const canvasEl = document.getElementById("stream-canvas");
    if (btn) {
        if (touchEnabled) {
            btn.textContent = "TOUCH: ON";
            btn.className = "px-3 py-1 rounded font-bold bg-emerald-950 text-emerald-400 border border-emerald-700 hover:bg-emerald-900 transition";
        } else {
            btn.textContent = "TOUCH: OFF";
            btn.className = "px-3 py-1 rounded font-bold bg-rose-950 text-rose-400 border border-rose-700 hover:bg-rose-900 transition";
        }
    }
    if (canvasEl) {
        canvasEl.classList.toggle("cursor-crosshair", touchEnabled);
        canvasEl.classList.toggle("cursor-not-allowed", !touchEnabled);
    }
}

function toggleTouchControl() {
    touchEnabled = !touchEnabled;
    applyTouchButtonState();
}

function setConnectionBadge(online) {
    const badge = document.getElementById("connection-status-badge");
    if (!badge) return;
    if (online) {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-emerald-950 text-emerald-400 border border-emerald-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-emerald-400 mr-1.5 animate-ping"></span> ONLINE';
    } else {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-rose-950 text-rose-400 border border-rose-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-rose-400 mr-1.5"></span> OFFLINE';
    }
}

function spawnRipple(xPct, yPct) {
    const layer = document.getElementById("touch-ripple-layer");
    if (!layer) return;
    const dot = document.createElement("span");
    dot.style.position = "absolute";
    dot.style.left = `${xPct}%`;
    dot.style.top = `${yPct}%`;
    dot.style.width = "16px";
    dot.style.height = "16px";
    dot.style.marginLeft = "-8px";
    dot.style.marginTop = "-8px";
    dot.style.borderRadius = "9999px";
    dot.style.border = "2px solid rgba(34, 211, 238, 0.9)";
    dot.style.background = "rgba(34, 211, 238, 0.25)";
    dot.style.transition = "transform 280ms ease-out, opacity 280ms ease-out";
    layer.appendChild(dot);

    requestAnimationFrame(() => {
        dot.style.transform = "scale(2.1)";
        dot.style.opacity = "0";
    });
    setTimeout(() => dot.remove(), 300);
}

function renderDeviceStatusData(data) {
    const fpsEl = document.getElementById("fps-counter");
    const telGrid = document.getElementById("live-telemetry-grid");
    const isOnline = Boolean(data && data.online && data.device);
    setConnectionBadge(isOnline);

    if (!isOnline) {
        if (fpsEl) fpsEl.innerText = "0";
        if (telGrid) {
            telGrid.innerHTML = `
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Device</span><div class="text-sm font-bold text-slate-400 mt-1">Disconnected</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold text-slate-400 mt-1">N/A</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Capture</span><div class="text-sm font-bold text-slate-400 mt-1">N/A</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Seen</span><div class="text-xs font-bold text-slate-400 mt-1">Never</div></div>
            `;
        }
        return;
    }

    const dev = data.device;
    if (fpsEl && !dev.capture_running) fpsEl.innerText = "IDLE";
    if (telGrid) {
        telGrid.innerHTML = `
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Model</span><div class="text-sm font-bold text-cyan-400 mt-1">${dev.model || "Android"} (SDK ${dev.sdk || "?"})</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold ${dev.accessibility_enabled ? "text-emerald-400" : "text-amber-400"} mt-1">${dev.accessibility_enabled ? "ACTIVE" : "OFF"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Screen Capture</span><div class="text-sm font-bold ${dev.capture_running ? "text-emerald-400" : "text-slate-400"} mt-1">${dev.capture_running ? "RUNNING" : "STOPPED"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Heartbeat</span><div class="text-xs font-bold text-cyan-400 mt-1">${dev.last_seen ? new Date(dev.last_seen).toLocaleTimeString() : "--"}</div></div>
        `;
    }
}

async function sendCommand(commandObj) {
    const room = getRoomKey();
    if (viewerWs && viewerWs.readyState === WebSocket.OPEN) {
        try {
            viewerWs.send(JSON.stringify({
                type: "command",
                device_id: room,
                command: commandObj
            }));
            return;
        } catch (e) {}
    }

    try {
        const res = await fetch(`${API_BASE_URL}/api/command`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ device_id: room, command: commandObj })
        });
        const data = await res.json();
        appendLogLine(`[CMD QUEUED] ${JSON.stringify(commandObj)} -> ok=${Boolean(data.queued)}`, "text-cyan-400");
    } catch (err) {
        appendLogLine(`[CMD ERROR] ${err.message}`, "text-rose-400");
    }
}

async function pollDeviceStatus() {
    if (wsConnected) return;
    try {
        const room = getRoomKey();
        const res = await fetch(`${API_BASE_URL}/api/devices/${encodeURIComponent(room)}`, { cache: "no-store" });
        const data = await res.json();
        renderDeviceStatusData(data);
    } catch (err) {
        setConnectionBadge(false);
    }
}

const canvas = document.getElementById("stream-canvas");
let frameInFlight = false;
let frameDrawing = false;

async function drawFrameBlob(blob) {
    if (!canvas || !blob || frameDrawing) return;
    frameDrawing = true;
    try {
        const ctx = canvas.getContext("2d");
        const bitmap = await createImageBitmap(blob);
        ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
        bitmap.close();

        const now = performance.now();
        frameTimestamps.push(now);
        frameTimestamps = frameTimestamps.filter(t => now - t <= 2000);
        const fpsEl = document.getElementById("fps-counter");
        if (fpsEl) fpsEl.innerText = `${Math.max(1, Math.round(frameTimestamps.length / 2))}`;
    } catch (e) {}
    finally { frameDrawing = false; }
}

if (canvas) {
    const ctx = canvas.getContext("2d");
    canvas.width = 360;
    canvas.height = 760;
    ctx.fillStyle = "#090d16";
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = "#64748b";
    ctx.font = "12px monospace";
    ctx.fillText("Awaiting Live Screen Stream...", 75, 380);

    function getPctCoords(e) {
        const rect = canvas.getBoundingClientRect();
        return {
            xPct: Math.max(0, Math.min(100, ((e.clientX - rect.left) / rect.width) * 100)),
            yPct: Math.max(0, Math.min(100, ((e.clientY - rect.top) / rect.height) * 100))
        };
    }

    canvas.addEventListener("pointermove", (e) => {
        const { xPct, yPct } = getPctCoords(e);
        const posX = document.getElementById("pos-x");
        const posY = document.getElementById("pos-y");
        if (posX) posX.innerText = `${Math.round(xPct)}%`;
        if (posY) posY.innerText = `${Math.round(yPct)}%`;
    });

    let dragStart = null;
    canvas.addEventListener("pointerdown", (e) => {
        if (!touchEnabled) return;
        canvas.setPointerCapture(e.pointerId);
        const { xPct, yPct } = getPctCoords(e);
        dragStart = { xPct, yPct, time: performance.now() };
        spawnRipple(xPct, yPct);
    });

    canvas.addEventListener("pointerup", (e) => {
        if (!touchEnabled || !dragStart) return;
        const { xPct, yPct } = getPctCoords(e);
        const dist = Math.hypot(xPct - dragStart.xPct, yPct - dragStart.yPct);
        const duration = Math.round(performance.now() - dragStart.time);
        spawnRipple(xPct, yPct);

        if (dist < 2.5) {
            sendCommand({ type: "tap", x_pct: Number(xPct.toFixed(2)), y_pct: Number(yPct.toFixed(2)) });
        } else {
            sendCommand({
                type: "swipe",
                x1_pct: Number(dragStart.xPct.toFixed(2)),
                y1_pct: Number(dragStart.yPct.toFixed(2)),
                x2_pct: Number(xPct.toFixed(2)),
                y2_pct: Number(yPct.toFixed(2)),
                duration_ms: Math.max(100, Math.min(duration || 220, 1200))
            });
        }
        dragStart = null;
    });

    setInterval(async () => {
        if (wsConnected || frameInFlight) return;
        frameInFlight = true;
        try {
            const room = getRoomKey();
            const res = await fetch(`${API_BASE_URL}/api/frame/${encodeURIComponent(room)}?t=${Date.now()}`, { cache: "no-store" });
            if (res.status === 200) await drawFrameBlob(await res.blob());
        } catch (e) {}
        finally { frameInFlight = false; }
    }, 450);
}

function connectViewerWebSocket() {
    if (viewerWs && (viewerWs.readyState === WebSocket.OPEN || viewerWs.readyState === WebSocket.CONNECTING)) return;
    try {
        const room = getRoomKey();
        viewerWs = new WebSocket(`${WS_BASE_URL}/ws/viewer/${encodeURIComponent(room)}`);
        viewerWs.binaryType = "blob";
        viewerWs.onopen = () => {
            wsConnected = true;
            appendLogLine(`[WS] Live viewer connected for ${room}`, "text-emerald-400");
        };
        viewerWs.onmessage = async (event) => {
            if (event.data instanceof Blob) {
                await drawFrameBlob(event.data);
                return;
            }
            try {
                const msg = JSON.parse(event.data);
                if (msg.type === "status") renderDeviceStatusData(msg);
                else if (msg.type === "cmd_ack") appendLogLine(`[CMD QUEUED] ${JSON.stringify(msg.command)} -> ok=true`, "text-cyan-400");
            } catch (e) {}
        };
        viewerWs.onclose = () => {
            wsConnected = false;
            if (!reconnectTimer) {
                reconnectTimer = setTimeout(() => {
                    reconnectTimer = null;
                    connectViewerWebSocket();
                }, 2000);
            }
        };
        viewerWs.onerror = () => { wsConnected = false; };
    } catch (e) { wsConnected = false; }
}

function reconnectViewerWebSocket() {
    wsConnected = false;
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
    if (viewerWs) { try { viewerWs.close(); } catch (e) {} viewerWs = null; }
    connectViewerWebSocket();
}

function sendKey(keyCode) { sendCommand({ type: "key", key: keyCode }); }

function executeShellCommand() {
    const input = document.getElementById("terminal-input");
    if (!input || !input.value.trim()) return;
    const cmd = input.value.trim();
    appendLogLine(`$ ${cmd}`, "text-emerald-400");
    sendCommand({ type: "shell", command: cmd });
    input.value = "";
}

syncSessionUI();
applyTouchButtonState();
connectViewerWebSocket();
pollDeviceStatus();
setInterval(pollDeviceStatus, 3000);