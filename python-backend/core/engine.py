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


def sanitize_device_id(device_id: str | None) -> str:
    raw = (device_id or "ANDROID_AGENT_01").strip()
    cleaned = re.sub(r"[^A-Za-z0-9_-]", "_", raw)
    return cleaned or "ANDROID_AGENT_01"


def make_room_key(device_id: str | None, user: str | None = None) -> str:
    dev = sanitize_device_id(device_id)
    uk = normalize_user_key(user)
    if uk and dev.startswith(f"{uk}__"):
        return dev
    return f"{uk}__{dev}" if uk else dev


class EngineSession:
    def __init__(self, max_queue_size: int = 30):
        self.max_queue_size = max_queue_size
        self.device_sockets: dict[str, WebSocket] = {}
        self.viewer_sockets: dict[str, set[WebSocket]] = {}
        self.devices: dict[str, dict] = {}
        self.command_queues: dict[str, deque] = {}
        self.frames: dict[str, dict] = {}

    def resolve_device_record(self, device_id: str, user: str | None = None) -> tuple[str, dict | None]:
        room_key = make_room_key(device_id, user)
        if room_key in self.devices:
            return room_key, self.devices[room_key]
        raw_dev = sanitize_device_id(device_id)
        if raw_dev in self.devices:
            return raw_dev, self.devices[raw_dev]
        return room_key, None

    def resolve_frame_record(self, device_id: str, user: str | None = None) -> dict | None:
        room_key = make_room_key(device_id, user)
        if room_key in self.frames:
            return self.frames[room_key]
        raw_dev = sanitize_device_id(device_id)
        return self.frames.get(raw_dev)

    def record_heartbeat(self, payload: dict, user: str | None = None) -> dict:
        owner = (user or payload.get("owner_gmail") or payload.get("user") or "").strip().lower()
        device_id = sanitize_device_id(payload.get("device_id"))
        room_key = make_room_key(device_id, owner)
        prev = self.devices.get(room_key, {})

        record = {
            "room_key": room_key,
            "device_id": device_id,
            "owner_gmail": owner or prev.get("owner_gmail", ""),
            "model": payload.get("model") or prev.get("model") or "Android",
            "sdk": payload.get("sdk") if payload.get("sdk") is not None else prev.get("sdk"),
            "accessibility_enabled": bool(
                payload.get("accessibility_enabled", prev.get("accessibility_enabled", False))
            ),
            "capture_running": bool(
                payload.get("capture_running", prev.get("capture_running", False))
            ),
            "ws_connected": room_key in self.device_sockets,
            "status": "online",
            "last_seen": datetime.now(timezone.utc).isoformat(),
        }
        self.devices[room_key] = record
        return record

    def enqueue_command(self, room_key: str, command: dict) -> int:
        q = self.command_queues.setdefault(room_key, deque())
        cmd_type = (command.get("type") or "").lower()
        if len(q) >= self.max_queue_size:
            q.popleft()
        if cmd_type in ("tap", "swipe") and len(q) >= 8:
            q.popleft()
        q.append(command)
        return len(q)

    def pop_command(self, room_key: str) -> dict | None:
        q = self.command_queues.get(room_key)
        if q and len(q) > 0:
            return q.popleft()
        return None

    def store_frame(self, room_key: str, jpeg_bytes: bytes) -> None:
        self.frames[room_key] = {
            "data": jpeg_bytes,
            "ts": time.time(),
        }
        if room_key in self.devices:
            self.devices[room_key]["capture_running"] = True
            self.devices[room_key]["status"] = "online"
            self.devices[room_key]["last_seen"] = datetime.now(timezone.utc).isoformat()

    def get_frame(self, room_key: str) -> dict | None:
        return self.frames.get(room_key)

    async def broadcast_status(self, room_key: str) -> None:
        viewers = list(self.viewer_sockets.get(room_key, set()))
        if not viewers:
            return
        dev = self.devices.get(room_key)
        is_online = bool(dev and dev.get("status") == "online")
        payload = json.dumps({
            "type": "status",
            "room_key": room_key,
            "online": is_online,
            "device": dev,
        })
        dead = []
        for ws in viewers:
            try:
                await ws.send_text(payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.viewer_sockets.get(room_key, set()).discard(ws)

    async def broadcast_frame(self, room_key: str, jpeg_bytes: bytes) -> None:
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

    async def push_commands_to_device(self, room_key: str) -> bool:
        ws = self.device_sockets.get(room_key)
        if not ws:
            return False
        q = self.command_queues.get(room_key)
        pushed = False
        while q and len(q) > 0:
            cmd = q.popleft()
            await ws.send_text(json.dumps({"type": "command", "command": cmd}))
            pushed = True
        return pushed

    async def handle_device_ws(
        self,
        websocket: WebSocket,
        device_id: str,
        user: str | None = None,
    ) -> None:
        room_key = make_room_key(device_id, user)
        await websocket.accept()
        self.device_sockets[room_key] = websocket
        self.record_heartbeat({"device_id": device_id, "status": "online"}, user=user)
        await self.broadcast_status(room_key)
        await self.push_commands_to_device(room_key)

        try:
            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    break
                if msg.get("bytes"):
                    frame_bytes = msg["bytes"]
                    self.store_frame(room_key, frame_bytes)
                    await self.broadcast_frame(room_key, frame_bytes)
                elif msg.get("text"):
                    try:
                        data = json.loads(msg["text"])
                    except Exception:
                        data = {}
                    msg_type = (data.get("type") or "").lower()
                    if msg_type == "heartbeat":
                        hb = dict(data)
                        hb["device_id"] = sanitize_device_id(device_id)
                        self.record_heartbeat(hb, user=user)
                        await self.broadcast_status(room_key)
                    elif msg_type == "ready":
                        if room_key in self.devices:
                            self.devices[room_key]["ws_connected"] = True
                            self.devices[room_key]["status"] = "online"
                            self.devices[room_key]["last_seen"] = datetime.now(timezone.utc).isoformat()
                        await self.broadcast_status(room_key)
                        await self.push_commands_to_device(room_key)
                    elif msg_type == "pong":
                        if room_key in self.devices:
                            self.devices[room_key]["last_seen"] = datetime.now(timezone.utc).isoformat()
                        await self.broadcast_status(room_key)
        except Exception:
            pass
        finally:
            if self.device_sockets.get(room_key) is websocket:
                self.device_sockets.pop(room_key, None)
            if room_key in self.devices:
                self.devices[room_key]["ws_connected"] = False
                self.devices[room_key]["status"] = "offline"
            await self.broadcast_status(room_key)

    async def handle_viewer_ws(
        self,
        websocket: WebSocket,
        device_id: str,
        user: str | None = None,
    ) -> None:
        room_key, dev = self.resolve_device_record(device_id, user)
        await websocket.accept()
        viewers = self.viewer_sockets.setdefault(room_key, set())
        viewers.add(websocket)

        try:
            await websocket.send_text(json.dumps({
                "type": "status",
                "room_key": room_key,
                "online": bool(dev and dev.get("status") == "online"),
                "device": dev,
            }))
            latest = self.resolve_frame_record(device_id, user)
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
                    msg_type = (data.get("type") or "").lower()
                    if msg_type == "command" and isinstance(data.get("command"), dict):
                        target_room = make_room_key(data.get("device_id") or device_id, data.get("user") or user)
                        self.enqueue_command(target_room, data["command"])
                        pushed = await self.push_commands_to_device(target_room)
                        await websocket.send_text(json.dumps({
                            "type": "cmd_ack",
                            "queued": True,
                            "pushed_ws": pushed,
                            "room_key": target_room,
                            "command": data["command"],
                        }))
                    elif msg_type == "ping_test":
                        target_room = make_room_key(data.get("device_id") or device_id, data.get("user") or user)
                        dev_ws_open = target_room in self.device_sockets
                        current_dev = self.devices.get(target_room)
                        if dev_ws_open:
                            self.enqueue_command(target_room, {"type": "ping_test", "ts": time.time()})
                            await self.push_commands_to_device(target_room)
                        await websocket.send_text(json.dumps({
                            "type": "ping_test_result",
                            "room_key": target_room,
                            "device_ws_connected": dev_ws_open,
                            "online": bool(current_dev and current_dev.get("status") == "online"),
                            "device": current_dev,
                        }))
        except Exception:
            pass
        finally:
            self.viewer_sockets.get(room_key, set()).discard(websocket)