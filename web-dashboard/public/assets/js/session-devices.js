// session-devices.js
const API_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
const WS_BASE_URL = API_BASE_URL.replace(/^http/, "ws");
const FIREBASE_DB_URL = "https://android-remote-control-history-default-rtdb.firebaseio.com";
const urlParams = new URLSearchParams(window.location.search);

let DEVICE_ID = (urlParams.get("device") || localStorage.getItem("nexus_device_id") || "ANDROID_AGENT_01").trim();
let ACTIVE_USER = (urlParams.get("user") || localStorage.getItem("nexus_gmail_user") || "").trim().toLowerCase();

function gmailToKey(email) {
    return email.trim().toLowerCase().replace(/[^a-z0-9_-]/g, "_");
}

function getRoomKey() {
    return ACTIVE_USER ? `${gmailToKey(ACTIVE_USER)}__${DEVICE_ID}` : DEVICE_ID;
}

function isVerifiedGmailSession() {
    return Boolean(ACTIVE_USER && ACTIVE_USER.endsWith("@gmail.com"));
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

    const fakeBanner = document.getElementById("guest-fake-dashboard-banner");
    if (fakeBanner) {
        fakeBanner.classList.toggle("hidden", isVerifiedGmailSession());
    }
}

async function downloadVerifiedDashboardApk() {
    const btn = document.getElementById("header-download-apk");
    if (!ACTIVE_USER) {
        window.location.href = "login.html";
        return;
    }
    const cleanDev = (DEVICE_ID || "").trim().replace(/[^A-Za-z0-9_-]/g, "_");
    if (!cleanDev) {
        appendLogLine("[APK] Select or add a registered Device ID before downloading APK.", "text-amber-300");
        return;
    }

    const prevText = btn ? btn.innerText : "Download APK";
    if (btn) {
        btn.disabled = true;
        btn.innerText = "Verifying...";
    }

    try {
        const verifyUrl = `${API_BASE_URL}/api/apk/verify?user=${encodeURIComponent(ACTIVE_USER)}&device_id=${encodeURIComponent(cleanDev)}`;
        const res = await fetch(verifyUrl, { cache: "no-store" });
        const data = await res.json();

        if (!res.ok || !data.verified) {
            appendLogLine(`[APK DENIED] ${data.detail || "Device not registered under this Gmail."}`, "text-rose-400");
            return;
        }

        const rawUrl = data.download_url || "";
        const targetUrl = /^https?:\/\//i.test(rawUrl)
            ? rawUrl
            : `${API_BASE_URL}${rawUrl.startsWith("/") ? rawUrl : `/api/apk/download?user=${encodeURIComponent(ACTIVE_USER)}&device_id=${encodeURIComponent(cleanDev)}`}`;

        appendLogLine(`[APK VERIFIED] ${ACTIVE_USER} + ${cleanDev} -> opening ${targetUrl}`, "text-emerald-400");

        const a = document.createElement("a");
        a.href = targetUrl;
        a.target = "_blank";
        a.rel = "noopener noreferrer";
        a.download = data.filename || "app-debug.apk";
        document.body.appendChild(a);
        a.click();
        a.remove();
    } catch (err) {
        appendLogLine(`[APK ERROR] ${err.message}`, "text-rose-400");
    } finally {
        if (btn) {
            btn.disabled = false;
            btn.innerText = prevText;
        }
    }
}

function logoutUser() {
    ACTIVE_USER = "";
    localStorage.removeItem("nexus_gmail_user");
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.delete("user");
    window.history.replaceState({}, "", nextUrl.toString());
    syncSessionUI();
    appendLogLine("[SESSION] Signed out; switched to Guest preview mode.", "text-amber-300");
    if (typeof reconnectViewerWebSocket === "function") reconnectViewerWebSocket();
    if (typeof pollDeviceStatus === "function") pollDeviceStatus();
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

function renderQuickDeviceSwitcher(entries) {
    const wrap = document.getElementById("quick-device-pills");
    if (!wrap) return;
    if (!ACTIVE_USER) {
        wrap.innerHTML = `<span class="text-slate-400">Paired Devices:</span> <a href="login.html" class="text-cyan-400 underline">Sign in with Gmail</a>`;
        return;
    }
    if (!entries || entries.length === 0) {
        wrap.innerHTML = `<span class="text-slate-400">Paired Devices:</span> <span class="text-slate-500">None yet for ${ACTIVE_USER}</span>`;
        return;
    }
    const pills = entries.map(([devId, info]) => {
        const label = (info && info.label) ? info.label : devId;
        const active = devId === DEVICE_ID;
        const cls = active
            ? "px-3 py-1 rounded-lg bg-cyan-500 text-slate-950 font-bold"
            : "px-3 py-1 rounded-lg bg-slate-950 hover:bg-slate-800 text-slate-200 border border-slate-700";
        return `<button type="button" onclick="selectActiveDevice('${devId}')" class="${cls}">${label} (${devId})</button>`;
    }).join("");
    wrap.innerHTML = `<span class="text-slate-400 mr-1">Switch Device:</span>${pills}`;
}

async function loadUserDevices() {
    const tbody = document.getElementById("user-devices-tbody");
    if (!ACTIVE_USER) {
        renderQuickDeviceSwitcher([]);
        if (tbody) {
            tbody.innerHTML = `<tr><td colspan="3" class="p-4 text-center text-slate-400">Guest mode active. <a href="login.html" class="text-cyan-400 underline">Sign in with Gmail</a> to manage your devices.</td></tr>`;
        }
        return;
    }
    const key = gmailToKey(ACTIVE_USER);
    try {
        const res = await fetch(`${FIREBASE_DB_URL}/users/${key}/devices.json`, { cache: "no-store" });
        const data = await res.json();
        const entries = data && typeof data === "object" ? Object.entries(data) : [];
        renderQuickDeviceSwitcher(entries);
        if (!tbody) return;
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
        if (tbody) {
            tbody.innerHTML = `<tr><td colspan="3" class="p-4 text-center text-rose-400">Failed to load devices: ${err.message}</td></tr>`;
        }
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
    if (devId === DEVICE_ID) {
        DEVICE_ID = "ANDROID_AGENT_01";
        localStorage.setItem("nexus_device_id", DEVICE_ID);
        syncSessionUI();
        if (typeof reconnectViewerWebSocket === "function") reconnectViewerWebSocket();
        if (typeof pollDeviceStatus === "function") pollDeviceStatus();
    }
    loadUserDevices();
}

function selectActiveDevice(devId) {
    const cleaned = (devId || "").trim().replace(/[^A-Za-z0-9_-]/g, "_") || "ANDROID_AGENT_01";
    DEVICE_ID = cleaned;
    localStorage.setItem("nexus_device_id", DEVICE_ID);
    const nextUrl = new URL(window.location.href);
    nextUrl.searchParams.set("device", DEVICE_ID);
    if (ACTIVE_USER) nextUrl.searchParams.set("user", ACTIVE_USER);
    window.history.replaceState({}, "", nextUrl.toString());
    syncSessionUI();
    appendLogLine(`[DEVICE SWITCH] Active target -> ${DEVICE_ID} (room=${getRoomKey()})`, "text-cyan-300");
    if (typeof reconnectViewerWebSocket === "function") reconnectViewerWebSocket();
    if (typeof pollDeviceStatus === "function") pollDeviceStatus();
    loadUserDevices();
    switchSection("live");
}