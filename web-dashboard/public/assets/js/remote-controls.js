// remote-controls.js
let touchEnabled = true;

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

async function sendCommand(commandObj) {
    if (!isVerifiedGmailSession()) {
        appendLogLine("[LOCKED PREVIEW] Sign in with a verified @gmail.com account to send live commands.", "text-amber-300");
        return;
    }

    const cleanDev = (DEVICE_ID || "ANDROID_AGENT_01").trim();
    const sentAt = performance.now();
    const payload = {
        type: "command",
        device_id: cleanDev,
        user: ACTIVE_USER || undefined,
        command: commandObj
    };

    if (viewerWs && viewerWs.readyState === WebSocket.OPEN) {
        try {
            viewerWs.send(JSON.stringify(payload));
            const rttMs = Math.max(1, Math.round(performance.now() - sentAt));
            if (typeof recordCommandDispatchRtt === "function") {
                recordCommandDispatchRtt(rttMs);
            }
            return;
        } catch (e) {}
    }

    try {
        const qs = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/command${qs}`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                device_id: cleanDev,
                user: ACTIVE_USER || undefined,
                command: commandObj
            })
        });
        const rttMs = Math.max(1, Math.round(performance.now() - sentAt));
        if (typeof recordCommandDispatchRtt === "function") {
            recordCommandDispatchRtt(rttMs);
        }
        const data = await res.json();
        appendLogLine(
            `[CMD QUEUED] ${JSON.stringify(commandObj)} -> queued=${Boolean(data.queued)} pushed_ws=${Boolean(data.pushed_ws)} (${rttMs}ms)`,
            "text-cyan-400"
        );
    } catch (err) {
        appendLogLine(`[CMD ERROR] ${err.message}`, "text-rose-400");
    }
}

function sendKey(keyCode) {
    sendCommand({ type: "key", key: keyCode });
}

function sendPowerAction(actionName) {
    const cleanAction = (actionName || "").trim().toUpperCase();
    if (!cleanAction) return;
    appendLogLine(`[POWER ACTION] Dispatching ${cleanAction} to ${DEVICE_ID}...`, "text-amber-300");
    sendCommand({ type: "power", action: cleanAction });
}

async function runTestLiveConnection() {
    const btn = document.getElementById("test-live-conn-btn");
    const cleanDev = (DEVICE_ID || "ANDROID_AGENT_01").trim();
    const room = getRoomKey();

    if (btn) {
        btn.disabled = true;
        btn.innerText = "Testing...";
    }

    appendLogLine(`[LIVE TEST] Checking room=${room} (user=${ACTIVE_USER || "Guest"}, device=${cleanDev})...`, "text-cyan-300");
    const startMs = performance.now();

    try {
        if (viewerWs && viewerWs.readyState === WebSocket.OPEN) {
            viewerWs.send(JSON.stringify({
                type: "ping_test",
                device_id: cleanDev,
                user: ACTIVE_USER || undefined
            }));
        }

        const qs = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/devices/${encodeURIComponent(cleanDev)}${qs}`, {
            cache: "no-store"
        });
        const rttMs = Math.max(1, Math.round(performance.now() - startMs));
        if (typeof recordCommandDispatchRtt === "function") {
            recordCommandDispatchRtt(rttMs);
        }
        const data = await res.json();
        renderDeviceStatusData(data);

        const online = Boolean(data && data.online && data.device);
        const wsOpen = Boolean(data && data.device && data.device.ws_connected);
        const streaming = typeof isLiveFrameActive === "function" && isLiveFrameActive();
        const ageMs = typeof getLastFrameAgeMs === "function" ? getLastFrameAgeMs() : -1;
        const ageText = ageMs >= 0 ? `${ageMs}ms` : "none";

        appendLogLine(
            `[LIVE TEST RESULT] online=${online} | device_ws=${wsOpen} | streaming_frames=${streaming} | frame_age=${ageText} | rtt=${rttMs}ms`,
            online || streaming ? "text-emerald-400" : "text-amber-300"
        );
    } catch (err) {
        appendLogLine(`[LIVE TEST FAILED] ${err.message}`, "text-rose-400");
    } finally {
        if (btn) {
            btn.disabled = false;
            btn.innerText = "Test Live Connection";
        }
    }
}

function executeShellCommand() {
    const input = document.getElementById("terminal-input");
    if (!input || !input.value.trim()) return;
    const cmd = input.value.trim();
    appendLogLine(`$ ${cmd}`, "text-emerald-400");
    sendCommand({ type: "shell", command: cmd });
    input.value = "";
}

if (canvas) {
    function getPctCoords(e) {
        const rect = canvas.getBoundingClientRect();
        if (!rect.width || !rect.height) return { xPct: 0, yPct: 0 };
        return {
            xPct: Math.max(0.5, Math.min(99.5, ((e.clientX - rect.left) / rect.width) * 100)),
            yPct: Math.max(0.5, Math.min(99.5, ((e.clientY - rect.top) / rect.height) * 100))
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
        try { canvas.setPointerCapture(e.pointerId); } catch (_) {}
        const { xPct, yPct } = getPctCoords(e);
        dragStart = { xPct, yPct, time: performance.now(), pointerId: e.pointerId };
        spawnRipple(xPct, yPct);
    });

    canvas.addEventListener("pointerup", (e) => {
        if (!touchEnabled || !dragStart) return;
        try {
            if (canvas.hasPointerCapture && canvas.hasPointerCapture(e.pointerId)) {
                canvas.releasePointerCapture(e.pointerId);
            }
        } catch (_) {}

        const { xPct, yPct } = getPctCoords(e);
        const dist = Math.hypot(xPct - dragStart.xPct, yPct - dragStart.yPct);
        const duration = Math.round(performance.now() - dragStart.time);
        const start = dragStart;
        dragStart = null;

        if (dist < 4.5) {
            sendCommand({
                type: "tap",
                x_pct: Number(start.xPct.toFixed(2)),
                y_pct: Number(start.yPct.toFixed(2))
            });
        } else {
            spawnRipple(xPct, yPct);
            sendCommand({
                type: "swipe",
                x1_pct: Number(start.xPct.toFixed(2)),
                y1_pct: Number(start.yPct.toFixed(2)),
                x2_pct: Number(xPct.toFixed(2)),
                y2_pct: Number(yPct.toFixed(2)),
                duration_ms: Math.max(140, Math.min(duration || 240, 1200))
            });
        }
    });

    canvas.addEventListener("pointercancel", () => {
        dragStart = null;
    });
}