let frameTimestamps = [];
let viewerWs = null;
let wsConnected = false;
let reconnectTimer = null;
let frameInFlight = false;
let frameDrawing = false;
let lastWsFrameAt = 0;
let lastDeviceRecord = null;
let lastDeviceOnline = false;
let lastRttMs = null;

const canvas = document.getElementById("stream-canvas");
if (canvas) {
    const ctx = canvas.getContext("2d");
    canvas.width = 360;
    canvas.height = 760;
    ctx.fillStyle = "#090d16";
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = "#64748b";
    ctx.font = "12px monospace";
    ctx.fillText("Awaiting Live Screen Stream...", 75, 380);
}

function isLiveFrameActive() {
    return lastWsFrameAt > 0 && (performance.now() - lastWsFrameAt) < 4000;
}

function getLastFrameAgeMs() {
    if (!lastWsFrameAt) return -1;
    return Math.max(0, Math.round(performance.now() - lastWsFrameAt));
}

function recordCommandDispatchRtt(rttMs) {
    if (typeof rttMs === "number" && rttMs >= 0) {
        lastRttMs = Math.round(rttMs);
    }
}

function updateTopConnectionBadge() {
    const badge = document.getElementById("connection-status-badge");
    if (!badge) return;

    const streaming = isLiveFrameActive();
    if (streaming && lastDeviceOnline) {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-emerald-950 text-emerald-300 border border-emerald-600";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-emerald-400 mr-1.5 animate-ping"></span> LIVE CONNECTED';
    } else if (lastDeviceOnline) {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-emerald-950 text-emerald-400 border border-emerald-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-emerald-400 mr-1.5 animate-ping"></span> ONLINE';
    } else if (streaming) {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-cyan-950 text-cyan-300 border border-cyan-700";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-cyan-400 mr-1.5 animate-ping"></span> LIVE STREAM';
    } else {
        badge.className = "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-semibold bg-rose-950 text-rose-400 border border-rose-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-rose-400 mr-1.5"></span> OFFLINE';
    }
}

function renderTelemetryCards() {
    const fpsEl = document.getElementById("fps-counter");
    const telGrid = document.getElementById("live-telemetry-grid");
    const streaming = isLiveFrameActive();
    const dev = lastDeviceRecord;

    if (!lastDeviceOnline && !streaming) {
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

    if (fpsEl && !streaming && (!dev || !dev.capture_running)) {
        fpsEl.innerText = "IDLE";
    }

    const modelLabel = (dev && dev.model)
        ? `${dev.model} (SDK ${dev.sdk || "?"})`
        : (streaming ? `${DEVICE_ID} (Live Stream)` : DEVICE_ID);
    const accActive = Boolean(dev && dev.accessibility_enabled);
    const capActive = Boolean((dev && dev.capture_running) || streaming);
    const frameAge = getLastFrameAgeMs();
    const seenLabel = (dev && dev.last_seen)
        ? new Date(dev.last_seen).toLocaleTimeString()
        : (streaming ? "Live Now" : "--");
    const freshnessMeta = frameAge >= 0
        ? `Frame age: ${frameAge}ms${lastRttMs !== null ? ` · RTT: ${lastRttMs}ms` : ""}`
        : (lastRttMs !== null ? `RTT: ${lastRttMs}ms` : "");

    if (telGrid) {
        telGrid.innerHTML = `
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Device</span><div class="text-sm font-bold text-cyan-400 mt-1">${modelLabel}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold ${accActive ? "text-emerald-400" : "text-amber-400"} mt-1">${accActive ? "ACTIVE" : "OFF"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Screen Capture</span><div class="text-sm font-bold ${capActive ? "text-emerald-400" : "text-slate-400"} mt-1">${capActive ? "RUNNING" : "STOPPED"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Seen</span><div class="text-xs font-bold text-cyan-400 mt-1">${seenLabel}</div>${freshnessMeta ? `<div class="text-[10px] text-slate-400 mt-0.5">${freshnessMeta}</div>` : ""}</div>
        `;
    }
}

function renderDeviceStatusData(data) {
    lastDeviceOnline = Boolean(data && data.online && data.device);
    lastDeviceRecord = lastDeviceOnline ? data.device : null;
    updateTopConnectionBadge();
    renderTelemetryCards();
}

async function drawFrameBlob(blob) {
    if (!canvas || !blob || frameDrawing) return;
    frameDrawing = true;
    try {
        const ctx = canvas.getContext("2d");
        const bitmap = await createImageBitmap(blob);
        ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
        bitmap.close();

        lastWsFrameAt = performance.now();
        const now = lastWsFrameAt;
        frameTimestamps.push(now);
        frameTimestamps = frameTimestamps.filter(t => now - t <= 2000);
        const fpsEl = document.getElementById("fps-counter");
        if (fpsEl) fpsEl.innerText = `${Math.max(1, Math.round(frameTimestamps.length / 2))}`;
        updateTopConnectionBadge();
        renderTelemetryCards();
    } catch (e) {}
    finally { frameDrawing = false; }
}

async function pollDeviceStatus() {
    const startMs = performance.now();
    try {
        const room = getRoomKey();
        const userQuery = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/devices/${encodeURIComponent(DEVICE_ID)}${userQuery}`, { cache: "no-store" });
        recordCommandDispatchRtt(performance.now() - startMs);
        const data = await res.json();
        renderDeviceStatusData(data);
    } catch (err) {
        lastDeviceOnline = false;
        updateTopConnectionBadge();
        renderTelemetryCards();
    }
}

function isViewerWsActive() {
    return Boolean(
        wsConnected &&
        viewerWs &&
        viewerWs.readyState === WebSocket.OPEN &&
        isLiveFrameActive()
    );
}

function scheduleViewerReconnect(delayMs = 2000) {
    if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
    }
    reconnectTimer = setTimeout(() => {
        reconnectTimer = null;
        connectViewerWebSocket();
    }, delayMs);
}

function connectViewerWebSocket() {
    if (viewerWs && (viewerWs.readyState === WebSocket.OPEN || viewerWs.readyState === WebSocket.CONNECTING)) return;
    if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
    }
    try {
        const room = getRoomKey();
        const userQuery = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const socket = new WebSocket(`${WS_BASE_URL}/ws/viewer/${encodeURIComponent(DEVICE_ID)}${userQuery}`);
        viewerWs = socket;
        socket.binaryType = "blob";

        socket.onopen = () => {
            if (viewerWs !== socket) return;
            wsConnected = true;
            appendLogLine(`[WS] Live viewer connected for ${room} (HTTP frame polling paused when streaming)`, "text-emerald-400");
        };

        socket.onmessage = async (event) => {
            if (viewerWs !== socket) return;
            if (event.data instanceof Blob) {
                await drawFrameBlob(event.data);
                return;
            }
            if (event.data instanceof ArrayBuffer) {
                await drawFrameBlob(new Blob([event.data], { type: "image/jpeg" }));
                return;
            }
            try {
                const msg = JSON.parse(event.data);
                if (msg.type === "status") {
                    renderDeviceStatusData(msg);
                } else if (msg.type === "cmd_ack") {
                    appendLogLine(
                        `[CMD ACK] ${JSON.stringify(msg.command)} -> queued=${Boolean(msg.queued)} pushed_ws=${Boolean(msg.pushed_ws)}`,
                        "text-cyan-400"
                    );
                } else if (msg.type === "cmd_result") {
                    const ok = Boolean(msg.executed);
                    appendLogLine(
                        `[CMD EXEC] ${msg.detail || msg.cmd_type || "command"} -> ${ok ? "EXECUTED" : "FAILED"}`,
                        ok ? "text-emerald-400" : "text-amber-300"
                    );
                } else if (msg.type === "ping_test_result") {
                    appendLogLine(
                        `[LIVE TEST] room=${msg.room_key} online=${Boolean(msg.online)} device_ws=${Boolean(msg.device_ws_connected)}`,
                        msg.device_ws_connected ? "text-emerald-400" : "text-amber-300"
                    );
                }
            } catch (e) {}
        };

        socket.onclose = () => {
            if (viewerWs === socket) {
                wsConnected = false;
                viewerWs = null;
            }
            updateTopConnectionBadge();
            if (!document.hidden) {
                scheduleViewerReconnect(2000);
            }
        };

        socket.onerror = () => {
            if (viewerWs !== socket) return;
            wsConnected = false;
            updateTopConnectionBadge();
        };
    } catch (e) {
        wsConnected = false;
        updateTopConnectionBadge();
        if (!document.hidden) {
            scheduleViewerReconnect(2000);
        }
    }
}

function reconnectViewerWebSocket() {
    wsConnected = false;
    lastWsFrameAt = 0;
    lastDeviceOnline = false;
    lastDeviceRecord = null;
    lastRttMs = null;
    frameTimestamps = [];
    updateTopConnectionBadge();
    renderTelemetryCards();
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
    const oldWs = viewerWs;
    viewerWs = null;
    if (oldWs) { try { oldWs.close(1000, "switch"); } catch (e) {} }
    connectViewerWebSocket();
}

document.addEventListener("visibilitychange", () => {
    if (!document.hidden) {
        if (!viewerWs || (viewerWs.readyState !== WebSocket.OPEN && viewerWs.readyState !== WebSocket.CONNECTING)) {
            connectViewerWebSocket();
        }
        pollDeviceStatus();
    }
});

setInterval(() => {
    updateTopConnectionBadge();
    renderTelemetryCards();
}, 1000);

// Fallback HTTP poll runs only when WebSocket is not open or no WS frame arrived recently
setInterval(async () => {
    if (!canvas || frameInFlight || document.hidden) return;
    if (viewerWs && viewerWs.readyState === WebSocket.OPEN && isViewerWsActive()) return;
    frameInFlight = true;
    try {
        const userQuery = ACTIVE_USER ? `&user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/frame/${encodeURIComponent(DEVICE_ID)}?t=${Date.now()}${userQuery}`, { cache: "no-store" });
        if (res.status === 200) {
            await drawFrameBlob(await res.blob());
        }
    } catch (e) {}
    finally { frameInFlight = false; }
}, 800);
