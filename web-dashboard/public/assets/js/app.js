// app.js
syncSessionUI();
applyTouchButtonState();
connectViewerWebSocket();
pollDeviceStatus();
loadUserDevices();
setInterval(() => {
    pollDeviceStatus();
}, 4000);