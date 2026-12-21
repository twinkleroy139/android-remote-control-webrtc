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
        const qs = ACTIVE_USER ? `?user=${encodeURIComponent(ACTIVE_USER)}` : "";
        const res = await fetch(`${API_BASE_URL}/api/command${qs}`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ device_id: room, user: ACTIVE_USER || undefined, command: commandObj })
        });
        const data = await res.json();
        appendLogLine(`[CMD QUEUED] ${JSON.stringify(commandObj)} -> ok=${Boolean(data.queued)}`, "text-cyan-400");
    } catch (err) {
        appendLogLine(`[CMD ERROR] ${err.message}`, "text-rose-400");
    }
}

function sendKey(keyCode) {
    sendCommand({ type: "key", key: keyCode });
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