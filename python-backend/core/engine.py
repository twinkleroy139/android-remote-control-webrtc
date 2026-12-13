from collections import deque
from datetime import datetime, timezone
import time


class EngineSession:
    def __init__(self):
        self.active_connections = {}
        self.devices = {}
        self.command_queues = {}
        self.frames = {}

    def record_heartbeat(self, payload: dict):
        device_id = payload.get("device_id", "ANDROID_AGENT_01")
        self.devices[device_id] = {
            "device_id": device_id,
            "model": payload.get("model", "Unknown"),
            "sdk": payload.get("sdk"),
            "accessibility_enabled": bool(payload.get("accessibility_enabled", False)),
            "capture_running": bool(payload.get("capture_running", False)),
            "status": "online",
            "last_seen": datetime.now(timezone.utc).isoformat(),
        }
        return self.devices[device_id]

    def enqueue_command(self, device_id: str, command: dict):
        if device_id not in self.command_queues:
            self.command_queues[device_id] = deque()
        self.command_queues[device_id].append(command)

    def pop_command(self, device_id: str):
        q = self.command_queues.get(device_id)
        if q and len(q) > 0:
            return q.popleft()
        return None

    def store_frame(self, device_id: str, jpeg_bytes: bytes):
        self.frames[device_id] = {
            "data": jpeg_bytes,
            "ts": time.time(),
        }

    def get_frame(self, device_id: str):
        return self.frames.get(device_id)

    async def handle_connection(self, websocket, device_id: str):
        await websocket.accept()
        self.active_connections[device_id] = websocket
        try:
            while True:
                data = await websocket.receive_text()
                await websocket.send_text(f"ACK: {data}")
        except Exception:
            self.active_connections.pop(device_id, None)