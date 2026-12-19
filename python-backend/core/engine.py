from collections import deque
from datetime import datetime, timezone
import json
import re
import time
from fastapi import WebSocket


def normalize_user_key(user: str | None) -> str:
    if not user:
        return ""
    return re.sub(r"[^a-z0-9_-]", "_", user.strip().lower())


def make_room_key(device_id: str, user: str | None = None) -> str:
    dev = (device_id or "ANDROID_AGENT_01").strip()
    uk = normalize_user_key(user)
    return f"{uk}__{dev}" if uk else dev


class EngineSession:
    def __init__(self, max_queue_size: int = 25):
        self.max_queue_size = max_queue_size
        self.device_sockets: dict[str, WebSocket] = {}
        self.viewer_sockets: dict[str, set[WebSocket]] = {}
        self.devices: dict[str, dict] = {}
        self.command_queues: dict[str, deque] = {}
        self.frames: dict[str, dict] = {}

    def record_heartbeat(self, payload: dict, user: str | None = None):
        device_id = payload.get("device_id", "ANDROID_AGENT_01")
        owner = user or payload.get("owner_gmail") or payload.get("user") or ""
        room_key = make_room_key(device_id, owner)
        prev = self.devices.get(room_key, {})
        self.devices[room_key] = {
            "room_key": room_key,
            "device_id": device_id,
            "owner_gmail": owner or prev.get("owner_gmail", ""),
            "model": payload.get("model", prev.get("model", "Unknown")),
            "sdk": payload.get("sdk", prev.get("sdk")),
            "accessibility_enabled": bool(payload.get("accessibility_enabled", prev.get("accessibility_enabled", False))),
            "capture_running": bool(payload.get("capture_running", prev.get("capture_running", False))),
            "status": "online",
            "last_seen": datetime.now(timezone.utc).isoformat(),
        }
        return self.devices[room_key]

    def enqueue_command(self, room_key: str, command: dict):
        q = self.command_queues.setdefault(room_key, deque())
        cmd_type = (command.get("type") or "").lower()
        if len(q) >= self.max_queue_size:
            q.popleft()
        if cmd_type in ("tap", "swipe") and len(q) >= 8:
            q.popleft()
        q.append(command)
        return len(q)

    def pop_command(self, room_key: str):
        q = self.command_queues.get(room_key)
        if q and len(q) > 0:
            return q.popleft()
        return None

    def store_frame(self, room_key: str, jpeg_bytes: bytes):
        self.frames[room_key] = {
            "data": jpeg_bytes,
            "ts": time.time(),
        }

    def get_frame(self, room_key: str):
        return self.frames.get(room_key)

    async def _broadcast_status(self, room_key: str):
        viewers = list(self.viewer_sockets.get(room_key, set()))
        if not viewers:
            return
        payload = json.dumps({
            "type": "status",
            "online": room_key in self.devices,
            "device": self.devices.get(room_key),
        })
        dead = []
        for ws in viewers:
            try:
                await ws.send_text(payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.viewer_sockets.get(room_key, set()).discard(ws)

    async def _broadcast_frame(self, room_key: str, jpeg_bytes: bytes):
        viewers = list(self.viewer_sockets.get(room_key, set()))
        if not viewers:
            return
        dead = []
        for ws in viewers:
            try:
                await ws.send_bytes(jpeg_bytes)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.viewer_sockets.get(room_key, set()).discard(ws)

    async def push_commands_to_device(self, room_key: str):
        ws = self.device_sockets.get(room_key)
        if not ws:
            return
        q = self.command_queues.get(room_key)
        while q and len(q) > 0:
            cmd = q.popleft()
            await ws.send_text(json.dumps({"type": "command", "command": cmd}))

    async def handle_device_ws(self, websocket: WebSocket, device_id: str, user: str | None = None):
        room_key = make_room_key(device_id, user)
        await websocket.accept()
        self.device_sockets[room_key] = websocket
        self.record_heartbeat({"device_id": device_id, "status": "online"}, user=user)
        await self._broadcast_status(room_key)
        await self.push_commands_to_device(room_key)
        try:
            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    break
                if msg.get("bytes"):
                    frame_bytes = msg["bytes"]
                    self.store_frame(room_key, frame_bytes)
                    await self._broadcast_frame(room_key, frame_bytes)
                elif msg.get("text"):
                    try:
                        data = json.loads(msg["text"])
                    except Exception:
                        data = {}
                    if data.get("type") == "heartbeat":
                        hb = dict(data)
                        hb["device_id"] = device_id
                        self.record_heartbeat(hb, user=user)
                        await self._broadcast_status(room_key)
                    elif data.get("type") == "ready":
                        await self.push_commands_to_device(room_key)
        except Exception:
            pass
        finally:
            if self.device_sockets.get(room_key) is websocket:
                self.device_sockets.pop(room_key, None)
            await self._broadcast_status(room_key)

    async def handle_viewer_ws(self, websocket: WebSocket, device_id: str, user: str | None = None):
        room_key = make_room_key(device_id, user)
        await websocket.accept()
        viewers = self.viewer_sockets.setdefault(room_key, set())
        viewers.add(websocket)
        try:
            await websocket.send_text(json.dumps({
                "type": "status",
                "online": room_key in self.devices,
                "device": self.devices.get(room_key),
            }))
            latest = self.get_frame(room_key)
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
                        self.enqueue_command(room_key, data["command"])
                        await self.push_commands_to_device(room_key)
                        await websocket.send_text(json.dumps({
                            "type": "cmd_ack",
                            "queued": True,
                            "command": data["command"],
                        }))
        except Exception:
            pass
        finally:
            self.viewer_sockets.get(room_key, set()).discard(websocket)