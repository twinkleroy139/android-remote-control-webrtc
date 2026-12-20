syncSessionUI();
applyTouchButtonState();
connectViewerWebSocket();
pollDeviceStatus();
loadUserDevices();
setInterval(pollDeviceStatus, 3000);
