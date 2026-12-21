let frameTimestamps = [];
let viewerWs = null;
let wsConnected = false;
let reconnectTimer = null;
let frameInFlight = false;
let frameDrawing = false;
let lastWsFrameAt = 0;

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

function isViewerWsActive() {
    return Boolean(
        wsConnected &&
        viewerWs &&
        viewerWs.readyState === WebSocket.OPEN &&
        (performance.now() - lastWsFrameAt) < 4000
    );
}

function connectViewerWebSocket() {
    if (viewerWs && (viewerWs.readyState === WebSocket.OPEN || viewerWs.readyState === WebSocket.CONNECTING)) return;
    try {
        const room = getRoomKey();
        const userQuery = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        viewerWs = new WebSocket(`${WS_BASE_URL}/ws/viewer/${encodeURIComponent(room)}${userQuery}`);
        viewerWs.binaryType = "blob";
        viewerWs.onopen = () => {
            wsConnected = true;
            lastWsFrameAt = performance.now();
            appendLogLine(`[WS] Live viewer connected for ${room} (HTTP frame polling paused)`, "text-emerald-400");
        };
        viewerWs.onmessage = async (event) => {
            if (event.data instanceof Blob) {
                lastWsFrameAt = performance.now();
                await drawFrameBlob(event.data);
                return;
            }
            if (event.data instanceof ArrayBuffer) {
                lastWsFrameAt = performance.now();
                await drawFrameBlob(new Blob([event.data], { type: "image/jpeg" }));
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
    lastWsFrameAt = 0;
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
    if (viewerWs) { try { viewerWs.close(); } catch (e) {} viewerWs = null; }
    connectViewerWebSocket();
}

// Fallback HTTP poll runs only when WebSocket is not open or no WS frame arrived recently
setInterval(async () => {
    if (!canvas || frameInFlight) return;
    if (viewerWs && viewerWs.readyState === WebSocket.OPEN && isViewerWsActive()) return;
    frameInFlight = true;
    try {
        const room = getRoomKey();
        const userQuery = ACTIVE_USER ? `&user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/frame/${encodeURIComponent(room)}?t=${Date.now()}${userQuery}`, { cache: "no-store" });
        if (res.status === 200) await drawFrameBlob(await res.blob());
    } catch (e) {}
    finally { frameInFlight = false; }
}, 800);