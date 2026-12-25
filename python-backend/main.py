import os
import re
from typing import Any, Dict, Optional
from urllib.parse import quote
import httpx
from fastapi import FastAPI, HTTPException, Request, Response, WebSocket
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import RedirectResponse
from pydantic import BaseModel
from core.engine import EngineSession, make_room_key, sanitize_device_id

app = FastAPI(title="Nexus Remote Backend Engine")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

engine = EngineSession()

FIREBASE_DB_URL = os.getenv(
    "FIREBASE_DB_URL",
    "https://android-remote-control-history-default-rtdb.firebaseio.com",
).rstrip("/")

BACKEND_PUBLIC_URL = os.getenv(
    "BACKEND_PUBLIC_URL",
    "https://android-remote-control-webrtc.onrender.com",
).rstrip("/")

APK_RELEASE_URL = os.getenv(
    "APK_RELEASE_URL",
    "https://github.com/twinkleroy139/android-remote-control-webrtc/releases/download/v0.1.0-alpha/app-debug.apk",
)


def normalize_gmail_key(email: str) -> str:
    return re.sub(r"[^a-z0-9_-]", "_", email.strip().lower())


async def is_gmail_device_registered(email: str, device_id: str) -> bool:
    clean_email = (email or "").strip().lower()
    clean_dev = sanitize_device_id(device_id or "")
    if not clean_email.endswith("@gmail.com") or not clean_dev:
        return False

    user_key = normalize_gmail_key(clean_email)
    url = f"{FIREBASE_DB_URL}/users/{user_key}.json"
    async with httpx.AsyncClient(timeout=8.0) as client:
        resp = await client.get(url)
        if resp.status_code != 200:
            return False
        user_data = resp.json()

    if not isinstance(user_data, dict):
        return False

    devices = user_data.get("devices")
    if isinstance(devices, dict):
        if clean_dev in devices:
            return True
        for dev_val in devices.values():
            if isinstance(dev_val, dict) and sanitize_device_id(str(dev_val.get("device_id", ""))) == clean_dev:
                return True
    return False


class HeartbeatPayload(BaseModel):
    device_id: str = "ANDROID_AGENT_01"
    user: Optional[str] = None
    owner_gmail: Optional[str] = None
    model: Optional[str] = "Android"
    sdk: Optional[int] = None
    accessibility_enabled: Optional[bool] = False
    capture_running: Optional[bool] = False
    status: Optional[str] = "online"


class CommandPayload(BaseModel):
    device_id: str = "ANDROID_AGENT_01"
    user: Optional[str] = None
    command: Dict[str, Any]


@app.get("/health")
def health_check():
    return {"status": "ONLINE", "version": "1.2.0", "ws_streaming": True}


@app.get("/api/apk/verify")
async def verify_apk_access(user: str, device_id: str):
    clean_email = (user or "").strip().lower()
    clean_dev = sanitize_device_id(device_id or "")
    if not clean_email.endswith("@gmail.com"):
        raise HTTPException(status_code=400, detail="Valid @gmail.com address is required.")
    if not clean_dev:
        raise HTTPException(status_code=400, detail="Device ID is required.")

    verified = await is_gmail_device_registered(clean_email, clean_dev)
    if not verified:
        raise HTTPException(
            status_code=403,
            detail=f"Device '{clean_dev}' is not registered under '{clean_email}'. Add it in your workspace first.",
        )

    download_url = (
        f"{BACKEND_PUBLIC_URL}/api/apk/download?user={quote(clean_email)}&device_id={quote(clean_dev)}"
    )
    return {
        "verified": True,
        "user": clean_email,
        "device_id": clean_dev,
        "filename": "app-debug.apk",
        "download_url": download_url,
    }


@app.get("/api/apk/download")
async def download_verified_apk(user: str, device_id: str):
    clean_email = (user or "").strip().lower()
    clean_dev = sanitize_device_id(device_id or "")
    verified = await is_gmail_device_registered(clean_email, clean_dev)
    if not verified:
        raise HTTPException(
            status_code=403,
            detail="Unauthorized APK download: Gmail and Device ID must match a registered device.",
        )
    return RedirectResponse(url=APK_RELEASE_URL, status_code=302)


@app.post("/api/heartbeat")
async def post_heartbeat(payload: HeartbeatPayload, user: Optional[str] = None):
    owner = user or payload.owner_gmail or payload.user
    device = engine.record_heartbeat(payload.model_dump(), user=owner)
    await engine.broadcast_status(device["room_key"])
    return {"ok": True, "device": device}


@app.get("/api/devices/{device_id}")
def get_device_status(device_id: str, user: Optional[str] = None):
    room_key, device = engine.resolve_device_record(device_id, user)
    is_online = bool(device and device.get("status") == "online")
    if not device:
        return {"online": False, "device_id": sanitize_device_id(device_id), "room_key": room_key}
    return {"online": is_online, "room_key": room_key, "device": device}


@app.post("/api/command")
async def post_command(req: CommandPayload, user: Optional[str] = None):
    owner = user or req.user
    room_key = make_room_key(req.device_id, owner)
    engine.enqueue_command(room_key, req.command)
    pushed_ws = await engine.push_commands_to_device(room_key)
    return {
        "queued": True,
        "pushed_ws": pushed_ws,
        "device_id": sanitize_device_id(req.device_id),
        "room_key": room_key,
    }


@app.get("/api/commands/{device_id}")
def get_next_command(device_id: str, user: Optional[str] = None):
    room_key = make_room_key(device_id, user)
    cmd = engine.pop_command(room_key)
    if cmd is None:
        raw_dev = sanitize_device_id(device_id)
        if raw_dev != room_key:
            cmd = engine.pop_command(raw_dev)
    return cmd


@app.post("/api/frame/{device_id}")
async def post_frame(device_id: str, request: Request, user: Optional[str] = None):
    body = await request.body()
    room_key = make_room_key(device_id, user)
    if body:
        engine.store_frame(room_key, body)
        await engine.broadcast_frame(room_key, body)
        await engine.broadcast_status(room_key)
    return {"ok": True, "room_key": room_key, "bytes": len(body)}


@app.get("/api/frame/{device_id}")
def get_frame(device_id: str, user: Optional[str] = None):
    frame = engine.resolve_frame_record(device_id, user)
    if not frame or not frame.get("data"):
        return Response(status_code=204)
    return Response(
        content=frame["data"],
        media_type="image/jpeg",
        headers={
            "Cache-Control": "no-store, no-cache, must-revalidate",
            "X-Frame-Timestamp": str(frame["ts"]),
        },
    )


@app.websocket("/ws/device/{device_id}")
async def websocket_device(websocket: WebSocket, device_id: str, user: Optional[str] = None):
    await engine.handle_device_ws(websocket, device_id, user=user)


@app.websocket("/ws/viewer/{device_id}")
async def websocket_viewer(websocket: WebSocket, device_id: str, user: Optional[str] = None):
    await engine.handle_viewer_ws(websocket, device_id, user=user)


@app.websocket("/ws/signal/{device_id}")
async def websocket_signaling(websocket: WebSocket, device_id: str, user: Optional[str] = None):
    await engine.handle_viewer_ws(websocket, device_id, user=user)