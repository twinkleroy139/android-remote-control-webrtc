from collections import deque
from datetime import datetime, timezone
import json
import time
from fastapi import WebSocket


class EngineSession:
    def __init__(self, max_queue_size: int = 25):
        self.max_queue_size = max_queue_size
        self.device_sockets: dict[str, WebSocket] = {}
        self.viewer_sockets: dict[str, set[WebSocket]] = {}
        self.devices: dict[str, dict] = {}
        self.command_queues: dict[str, deque] = {}
        self.frames: dict[str, dict] = {}

    def record_heartbeat(self, payload: dict):
        device_id = payload.get("device_id", "ANDROID_AGENT_01")
        prev = self.devices.get(device_id, {})
        self.devices[device_id] = {
            "device_id": device_id,
            "model": payload.get("model", prev.get("model", "Unknown")),
            "sdk": payload.get("sdk", prev.get("sdk")),
            "accessibility_enabled": bool(payload.get("accessibility_enabled", prev.get("accessibility_enabled", False))),
            "capture_running": bool(payload.get("capture_running", prev.get("capture_running", False))),
            "status": "online",
            "last_seen": datetime.now(timezone.utc).isoformat(),
        }
        return self.devices[device_id]

    def enqueue_command(self, device_id: str, command: dict):
        q = self.command_queues.setdefault(device_id, deque())
        cmd_type = (command.get("type") or "").lower()
        # Keep rapid pointer bursts snappy by dropping stale taps/swipes if queue backs up
        if len(q) >= self.max_queue_size:
            q.popleft()
        if cmd_type in ("tap", "swipe") and len(q) >= 8:
            q.popleft()
        q.append(command)
        return len(q)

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

    async def _broadcast_status(self, device_id: str):
        viewers = list(self.viewer_sockets.get(device_id, set()))
        if not viewers:
            return
        payload = json.dumps({
            "type": "status",
            "online": device_id in self.devices,
            "device": self.devices.get(device_id),
        })
        dead = []
        for ws in viewers:
            try:
                await ws.send_text(payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.viewer_sockets.get(device_id, set()).discard(ws)

    async def _broadcast_frame(self, device_id: str, jpeg_bytes: bytes):
        viewers = list(self.viewer_sockets.get(device_id, set()))
        if not viewers:
            return
        dead = []
        for ws in viewers:
            try:
                await ws.send_bytes(jpeg_bytes)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.viewer_sockets.get(device_id, set()).discard(ws)

    async def push_commands_to_device(self, device_id: str):
        ws = self.device_sockets.get(device_id)
        if not ws:
            return
        q = self.command_queues.get(device_id)
        while q and len(q) > 0:
            cmd = q.popleft()
            await ws.send_text(json.dumps({"type": "command", "command": cmd}))

    async def handle_device_ws(self, websocket: WebSocket, device_id: str):
        await websocket.accept()
        self.device_sockets[device_id] = websocket
        self.record_heartbeat({"device_id": device_id, "status": "online"})
        await self._broadcast_status(device_id)
        await self.push_commands_to_device(device_id)
        try:
            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    break
                if msg.get("bytes"):
                    frame_bytes = msg["bytes"]
                    self.store_frame(device_id, frame_bytes)
                    await self._broadcast_frame(device_id, frame_bytes)
                elif msg.get("text"):
                    try:
                        data = json.loads(msg["text"])
                    except Exception:
                        data = {}
                    if data.get("type") == "heartbeat":
                        hb = dict(data)
                        hb["device_id"] = device_id
                        self.record_heartbeat(hb)
                        await self._broadcast_status(device_id)
                    elif data.get("type") == "ready":
                        await self.push_commands_to_device(device_id)
        except Exception:
            pass
        finally:
            if self.device_sockets.get(device_id) is websocket:
                self.device_sockets.pop(device_id, None)
            await self._broadcast_status(device_id)

    async def handle_viewer_ws(self, websocket: WebSocket, device_id: str):
        await websocket.accept()
        viewers = self.viewer_sockets.setdefault(device_id, set())
        viewers.add(websocket)
        try:
            await websocket.send_text(json.dumps({
                "type": "status",
                "online": device_id in self.devices,
                "device": self.devices.get(device_id),
            }))
            latest = self.get_frame(device_id)
            if latest and latest.get("data"):
                await websocket.send_bytes(latest["data"])

            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    break
                if msg.get("text"):
                    try:
                        data = json.loads(msg["text"])
                    except Exception:
                        data = {}
                    if data.get("type") == "command" and isinstance(data.get("command"), dict):
                        self.enqueue_command(device_id, data["command"])
                        await self.push_commands_to_device(device_id)
                        await websocket.send_text(json.dumps({
                            "type": "cmd_ack",
                            "queued": True,
                            "command": data["command"],
                        }))
        except Exception:
            pass
        finally:
            self.viewer_sockets.get(device_id, set()).discard(websocket)