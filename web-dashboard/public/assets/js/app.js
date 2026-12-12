const API_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
const DEVICE_ID = "ANDROID_AGENT_01";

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

async function sendCommand(commandObj) {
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
    const fpsEl = document.getElementById('fps-counter');
    const telContainer = document.querySelector('#panel-telemetry .grid');
    const fileBody = document.getElementById('file-list-body');

    try {
        const res = await fetch(`${API_BASE_URL}/api/devices/${DEVICE_ID}`, { cache: "no-store" });
        const data = await res.json();
        const isOnline = Boolean(data.online && data.device);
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
                fileBody.innerHTML = '<tr><td colspan="4" class="p-4 text-center text-slate-500">No live device file stream connected.</td></tr>';
            }
            return;
        }

        const dev = data.device;
        if (fpsEl) fpsEl.innerText = dev.capture_running ? "LIVE" : "IDLE";
        if (telContainer) {
            telContainer.innerHTML = `
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Model</span><div class="text-sm font-bold text-cyan-400 mt-1">${dev.model || "Android"} (SDK ${dev.sdk || "?"})</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Accessibility</span><div class="text-sm font-bold ${dev.accessibility_enabled ? "text-emerald-400" : "text-amber-400"} mt-1">${dev.accessibility_enabled ? "ACTIVE" : "OFF"}</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Screen Capture</span><div class="text-sm font-bold ${dev.capture_running ? "text-emerald-400" : "text-slate-400"} mt-1">${dev.capture_running ? "RUNNING" : "STOPPED"}</div></div>
                <div class="bg-slate-950 p-3 rounded-lg border border-slate-800"><span class="text-[10px] text-slate-500 uppercase">Last Heartbeat</span><div class="text-xs font-bold text-cyan-400 mt-1">${new Date(dev.last_seen).toLocaleTimeString()}</div></div>
            `;
        }
        if (fileBody && fileBody.innerText.includes("No live device file stream")) {
            fileBody.innerHTML = '<tr><td colspan="4" class="p-4 text-center text-slate-500">Device online. File listing bridge pending.</td></tr>';
        }
    } catch (err) {
        setConnectionBadge(false);
        if (fpsEl) fpsEl.innerText = "0";
    }
}

const canvas = document.getElementById('stream-canvas');
if (canvas) {
    const ctx = canvas.getContext('2d');
    canvas.width = 360;
    canvas.height = 760;

    ctx.fillStyle = '#090d16';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#64748b';
    ctx.font = '12px monospace';
    ctx.fillText('Awaiting Live Screen Stream...', 75, 380);

    canvas.addEventListener('mousemove', (e) => {
        const rect = canvas.getBoundingClientRect();
        const x = Math.round(((e.clientX - rect.left) / rect.width) * 100);
        const y = Math.round(((e.clientY - rect.top) / rect.height) * 100);
        const posX = document.getElementById('pos-x');
        const posY = document.getElementById('pos-y');
        if (posX) posX.innerText = `${x}%`;
        if (posY) posY.innerText = `${y}%`;
    });

    canvas.addEventListener('click', (e) => {
        const rect = canvas.getBoundingClientRect();
        const xPct = ((e.clientX - rect.left) / rect.width) * 100;
        const yPct = ((e.clientY - rect.top) / rect.height) * 100;
        sendCommand({ type: "tap", x_pct: Number(xPct.toFixed(2)), y_pct: Number(yPct.toFixed(2)) });
    });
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

pollDeviceStatus();
setInterval(pollDeviceStatus, 3000);