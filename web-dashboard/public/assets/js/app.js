syncSessionUI();
applyTouchButtonState();
connectViewerWebSocket();
pollDeviceStatus();
loadUserDevices();
setInterval(() => {
    if (!wsConnected) {
        pollDeviceStatus();
    }
}, 4000);