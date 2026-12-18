const API_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
const WS_BASE_URL = API_BASE_URL.replace(/^http/, "ws");
const urlParams = new URLSearchParams(window.location.search);

let DEVICE_ID = (urlParams.get("device") || localStorage.getItem("nexus_device_id") || "ANDROID_AGENT_01").trim();
let ACTIVE_USER = (urlParams.get("user") || localStorage.getItem("nexus_gmail_user") || "").trim();

let frameTimestamps = [];
let touchEnabled = true;
let viewerWs = null;
let wsConnected = false;
let reconnectTimer = null;

function syncHeaderBadges() {
    const gmailBadge = document.getElementById("gmail-user-badge");
    const authBtn = document.getElementById("gmail-auth-btn");
    const deviceBadge = document.getElementById("device-id-badge");

    if (gmailBadge) {
        gmailBadge.innerText = ACTIVE_USER || "Guest";
    }
    if (authBtn) {
        authBtn.innerText = ACTIVE_USER ? "Switch Gmail" : "Login / Signup";
    }
    if (deviceBadge) {
        deviceBadge.innerText = DEVICE_ID;
    }
}

function openGmailModal() {
    const modal = document.getElementById("gmail-auth-modal");
    const gInput = document.getElementById("modal-gmail-input");
    const dInput = document.getElementById("modal-device-input");
    if (gInput) gInput.value = ACTIVE_USER;
    if (dInput) dInput.value = DEVICE_ID;
    if (modal) {
        modal.classList.remove("hidden");
        modal.classList.add("flex");
    }
}

function closeGmailModal() {
    const modal = document.getElementById("gmail-auth-modal");
    if (modal) {
        modal.classList.add("hidden");
        modal.classList.remove("flex");
    }
}

function saveGmailSession() {
    const gInput = document.getElementById("modal-gmail-input");
    const dInput = document.getElementById("modal-device-input");
    const nextEmail = (gInput ? gInput.value : "").trim().toLowerCase();
    const nextDevice = (dInput ? dInput.value : "").trim();

    if (nextEmail && !nextEmail.endsWith("@gmail.com")) {
        appendLogLine("[AUTH] Please enter a valid @gmail.com address.", "text-rose-400");
        return;
    }

    ACTIVE_USER = nextEmail;
    if (nextDevice) {
        DEVICE_ID = nextDevice;
    }

    if (ACTIVE_USER) {
        localStorage.setItem("nexus_gmail_user", ACTIVE_USER);
    } else {
        localStorage.removeItem("nexus_gmail_user");
    }
    localStorage.setItem("nexus_device_id", DEVICE_ID);

    const nextUrl = new URL(window.location.href);
    if (ACTIVE_USER) {
        nextUrl.searchParams.set("user", ACTIVE_USER);
    } else {
        nextUrl.searchParams.delete("user");
    }
    nextUrl.searchParams.set("device", DEVICE_ID);
    window.history.replaceState({}, "", nextUrl.toString());

    syncHeaderBadges();
    closeGmailModal();
    reconnectViewerWebSocket();
    pollDeviceStatus();
    appendLogLine(`[SESSION] User=${ACTIVE_USER || "Guest"} | Device=${DEVICE_ID}`, "text-cyan-400");
}

function clearGmailSession() {
    ACTIVE_USER = "";
    localStorage.removeItem("nexus_gmail_user");
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.delete("user");
    window.history.replaceState({}, "", nextUrl.toString());
    syncHeaderBadges();
    closeGmailModal();
    appendLogLine("[SESSION] Logged out Gmail session.", "text-amber-400");
}

function promptSwitchDevice() {
    const entered = window.prompt("Enter Device ID (e.g. phone_1, phone_2, ANDROID_AGENT_01):", DEVICE_ID);
    if (!entered || !entered.trim()) return;
    DEVICE_ID = entered.trim();
    localStorage.setItem("nexus_device_id", DEVICE_ID);
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.set("device", DEVICE_ID);
    window.history.replaceState({}, "", nextUrl.toString());
    syncHeaderBadges();
    reconnectViewerWebSocket();
    pollDeviceStatus();
    appendLogLine(`[DEVICE] Switched active target to ${DEVICE_ID}`, "text-cyan-400");
}

function applyTouchButtonState() {
    const btn = document.getElementById('touch-toggle-btn');
    const canvasEl = document.getElementById('stream-canvas');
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
        canvasEl.classList.toggle('cursor-crosshair', touchEnabled);
        canvasEl.classList.toggle('cursor-not-allowed', !touchEnabled);
    }
}

function toggleTouchControl() {
    touchEnabled = !touchEnabled;
    applyTouchButtonState();
    appendLogLine(
        touchEnabled ? "[TOUCH] Canvas touch & swipe enabled." : "[TOUCH] Canvas touch & swipe locked (view-only).",
        touchEnabled ? "text-emerald-400" : "text-amber-400"
    );
}

function switchTab(tabName) {
    ['files', 'telemetry', 'terminal', 'config'].forEach(tab => {
        const panel = document.getElementById(`panel-${tab}`);
        const btn = document.getElementById(`tab-${tab}`);
        if (!panel || !btn) return;
        if (tab === tabName) {
            panel.classList.remove('hidden');
            btn.classList.add('border-cyan-400', 'bg-slate-800/80', 'text-cyan-400');
            btn.classList.remove('border-transparent', 'text-slate-400');
        } else {
            panel.classList.add('hidden');
            btn.classList.remove('border-cyan-400', 'bg-slate-800/80', 'text-cyan-400');
            btn.classList.add('border-transparent', 'text-slate-400');
        }
    });
}

function setConnectionBadge(online) {
    const badge = document.getElementById('connection-status-badge');
    if (!badge) return;
    if (online) {
        badge.className = "inline-flex items-center px-2 py-0.5 rounded-full text-xs font-semibold bg-emerald-950 text-emerald-400 border border-emerald-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-emerald-400 mr-1.5 animate-ping"></span> ONLINE';
    } else {
        badge.className = "inline-flex items-center px-2 py-0.5 rounded-full text-xs font-semibold bg-rose-950 text-rose-400 border border-rose-800";
        badge.innerHTML = '<span class="h-1.5 w-1.5 rounded-full bg-rose-400 mr-1.5"></span> OFFLINE';
    }
}

function appendLogLine(text, colorClass = "text-emerald-400") {
    const output = document.getElementById('terminal-output');
    if (!output) return;
    const line = document.createElement('div');
    line.className = colorClass;
    line.innerText = text;
    output.appendChild(line);
    output.scrollTop = output.scrollHeight;
}

function spawnRipple(xPct, yPct) {
    const layer = document.getElementById('touch-ripple-layer');
    if (!layer) return;
    const dot = document.createElement('span');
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
    const fpsEl = document.getElementById('fps-counter');
    const telContainer = document.querySelector('#panel-telemetry .grid');
    const fileBody = document.getElementById('file-list-body');
    const isOnline = Boolean(data && data.online && data.device);
    setConnectionBadge(isOnline);

    if (!isOnline) {
        if (fpsEl) fpsEl.innerText = "0";
        if (telContainer) {
            telContainer.innerHTML = `
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Device</span><div class="text-sm font-bold text-slate-400 mt-1">Disconnected</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold text-slate-400 mt-1">N/A</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Capture</span><div class="text-sm font-bold text-slate-400 mt-1">N/A</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Seen</span><div class="text-xs font-bold text-slate-400 mt-1">Never</div></div>
            `;
        }
        if (fileBody) {
            fileBody.innerHTML = '<tr><td colspan="4" class="p-4 text-center text-slate-500">Device offline. Connect Nexus Agent to inspect storage.</td></tr>';
        }
        return;
    }

    const dev = data.device;
    if (fpsEl && !dev.capture_running) fpsEl.innerText = "IDLE";
    if (telContainer) {
        telContainer.innerHTML = `
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Model</span><div class="text-sm font-bold text-cyan-400 mt-1">${dev.model || "Android"} (SDK ${dev.sdk || "?"})</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold ${dev.accessibility_enabled ? "text-emerald-400" : "text-amber-400"} mt-1">${dev.accessibility_enabled ? "ACTIVE" : "OFF"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Screen Capture</span><div class="text-sm font-bold ${dev.capture_running ? "text-emerald-400" : "text-slate-400"} mt-1">${dev.capture_running ? "RUNNING" : "STOPPED"}</div></div>
            <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Heartbeat</span><div class="text-xs font-bold text-cyan-400 mt-1">${dev.last_seen ? new Date(dev.last_seen).toLocaleTimeString() : "--"}</div></div>
        `;
    }
    if (fileBody) {
        fileBody.innerHTML = '<tr><td colspan="4" class="p-4 text-center text-slate-400">Device online. Live storage directory bridge not yet enabled on agent.</td></tr>';
    }
}

async function sendCommand(commandObj) {
    if (viewerWs && viewerWs.readyState === WebSocket.OPEN) {
        try {
            viewerWs.send(JSON.stringify({
                type: "command",
                device_id: DEVICE_ID,
                command: commandObj
            }));
            return;
        } catch (e) {
            // Fall back to HTTP POST below
        }
    }

    try {
        const res = await fetch(`${API_BASE_URL}/api/command`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                device_id: DEVICE_ID,
                command: commandObj
            })
        });
        const data = await res.json();
        appendLogLine(`[CMD QUEUED] ${JSON.stringify(commandObj)} -> ok=${Boolean(data.queued)}`, "text-cyan-400");
    } catch (err) {
        appendLogLine(`[CMD ERROR] Failed to send command: ${err.message}`, "text-rose-400");
    }
}

async function pollDeviceStatus() {
    if (wsConnected) return;
    const fpsEl = document.getElementById('fps-counter');
    const fileBody = document.getElementById('file-list-body');
    try {
        const res = await fetch(`${API_BASE_URL}/api/devices/${encodeURIComponent(DEVICE_ID)}`, { cache: "no-store" });
        const data = await res.json();
        renderDeviceStatusData(data);
    } catch (err) {
        setConnectionBadge(false);
        if (fpsEl) fpsEl.innerText = "0";
        if (fileBody) {
            fileBody.innerHTML = '<tr><td colspan="4" class="p-4 text-center text-slate-500">Unable to reach backend file bridge.</td></tr>';
        }
    }
}

const canvas = document.getElementById('stream-canvas');
let frameInFlight = false;
let frameDrawing = false;

async function drawFrameBlob(blob) {
    if (!canvas || !blob || frameDrawing) return;
    frameDrawing = true;
    try {
        const ctx = canvas.getContext('2d');
        const bitmap = await createImageBitmap(blob);
        ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
        bitmap.close();

        const now = performance.now();
        frameTimestamps.push(now);
        frameTimestamps = frameTimestamps.filter(t => now - t <= 2000);
        const fpsEl = document.getElementById('fps-counter');
        if (fpsEl) {
            const approxFps = Math.max(1, Math.round(frameTimestamps.length / 2));
            fpsEl.innerText = `${approxFps}`;
        }
    } catch (e) {
        // Ignore decode hiccup on partial frame
    } finally {
        frameDrawing = false;
    }
}

if (canvas) {
    const ctx = canvas.getContext('2d');
    canvas.width = 360;
    canvas.height = 760;

    ctx.fillStyle = '#090d16';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#64748b';
    ctx.font = '12px monospace';
    ctx.fillText('Awaiting Live Screen Stream...', 75, 380);

    function getPctCoords(e) {
        const rect = canvas.getBoundingClientRect();
        const xPct = Math.max(0, Math.min(100, ((e.clientX - rect.left) / rect.width) * 100));
        const yPct = Math.max(0, Math.min(100, ((e.clientY - rect.top) / rect.height) * 100));
        return { xPct, yPct };
    }

    canvas.addEventListener('pointermove', (e) => {
        const { xPct, yPct } = getPctCoords(e);
        const posX = document.getElementById('pos-x');
        const posY = document.getElementById('pos-y');
        if (posX) posX.innerText = `${Math.round(xPct)}%`;
        if (posY) posY.innerText = `${Math.round(yPct)}%`;
    });

    let dragStart = null;
    canvas.addEventListener('pointerdown', (e) => {
        if (!touchEnabled) return;
        canvas.setPointerCapture(e.pointerId);
        const { xPct, yPct } = getPctCoords(e);
        dragStart = { xPct, yPct, time: performance.now() };
        spawnRipple(xPct, yPct);
    });

    canvas.addEventListener('pointerup', (e) => {
        if (!touchEnabled || !dragStart) return;
        const { xPct, yPct } = getPctCoords(e);
        const dx = xPct - dragStart.xPct;
        const dy = yPct - dragStart.yPct;
        const dist = Math.hypot(dx, dy);
        const duration = Math.round(performance.now() - dragStart.time);
        spawnRipple(xPct, yPct);

        if (dist < 2.5) {
            sendCommand({
                type: "tap",
                x_pct: Number(xPct.toFixed(2)),
                y_pct: Number(yPct.toFixed(2))
            });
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

    async function pollFrame() {
        if (wsConnected || frameInFlight) return;
        frameInFlight = true;
        try {
            const res = await fetch(`${API_BASE_URL}/api/frame/${encodeURIComponent(DEVICE_ID)}?t=${Date.now()}`, { cache: "no-store" });
            if (res.status === 200) {
                const blob = await res.blob();
                await drawFrameBlob(blob);
            }
        } catch (err) {
            // Keep previous frame on transient network timeout
        } finally {
            frameInFlight = false;
        }
    }

    pollFrame();
    setInterval(pollFrame, 450);
}

function connectViewerWebSocket() {
    if (viewerWs && (viewerWs.readyState === WebSocket.OPEN || viewerWs.readyState === WebSocket.CONNECTING)) {
        return;
    }
    try {
        viewerWs = new WebSocket(`${WS_BASE_URL}/ws/viewer/${encodeURIComponent(DEVICE_ID)}`);
        viewerWs.binaryType = "blob";

        viewerWs.onopen = () => {
            wsConnected = true;
            appendLogLine(`[WS] Live viewer connected for ${DEVICE_ID}`, "text-emerald-400");
        };

        viewerWs.onmessage = async (event) => {
            if (event.data instanceof Blob) {
                await drawFrameBlob(event.data);
                return;
            }
            try {
                const msg = JSON.parse(event.data);
                if (msg.type === "status") {
                    renderDeviceStatusData(msg);
                } else if (msg.type === "cmd_ack") {
                    appendLogLine(`[CMD QUEUED] ${JSON.stringify(msg.command)} -> ok=true`, "text-cyan-400");
                }
            } catch (e) {
                // Ignore non-JSON message
            }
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

        viewerWs.onerror = () => {
            wsConnected = false;
        };
    } catch (e) {
        wsConnected = false;
    }
}

function reconnectViewerWebSocket() {
    wsConnected = false;
    if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
    }
    if (viewerWs) {
        try { viewerWs.close(); } catch (e) {}
        viewerWs = null;
    }
    connectViewerWebSocket();
}

function sendKey(keyCode) {
    sendCommand({ type: "key", key: keyCode });
}

function executeShellCommand() {
    const input = document.getElementById('terminal-input');
    if (!input || input.value.trim() === '') return;
    const cmd = input.value.trim();
    appendLogLine(`$ ${cmd}`, "text-emerald-400");
    sendCommand({ type: "shell", command: cmd });
    input.value = '';
}

syncHeaderBadges();
applyTouchButtonState();
connectViewerWebSocket();
pollDeviceStatus();
setInterval(pollDeviceStatus, 3000);
function uploadFile() {
    appendLogLine("[FILES] File upload bridge not yet enabled on Android agent.", "text-amber-400");
    switchTab('terminal');
}