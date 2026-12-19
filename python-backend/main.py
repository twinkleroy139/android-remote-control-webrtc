from fastapi import FastAPI, Request, Response, WebSocket
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from typing import Any, Dict, Optional
from core.engine import EngineSession, make_room_key

app = FastAPI(title="Nexus Remote Backend Engine")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

engine = EngineSession()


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
    return {"status": "ONLINE", "version": "1.1.0"}


@app.post("/api/heartbeat")
def post_heartbeat(payload: HeartbeatPayload, user: Optional[str] = None):
    owner = user or payload.owner_gmail or payload.user
    device = engine.record_heartbeat(payload.model_dump(), user=owner)
    return {"ok": True, "device": device}


@app.get("/api/devices/{device_id}")
def get_device_status(device_id: str, user: Optional[str] = None):
    room_key = make_room_key(device_id, user)
    device = engine.devices.get(room_key) or engine.devices.get(device_id)
    if not device:
        return {"online": False, "device_id": device_id, "room_key": room_key}
    return {"online": True, "device": device}


@app.post("/api/command")
async def post_command(req: CommandPayload, user: Optional[str] = None):
    owner = user or req.user
    room_key = make_room_key(req.device_id, owner)
    engine.enqueue_command(room_key, req.command)
    await engine.push_commands_to_device(room_key)
    return {"queued": True, "device_id": req.device_id, "room_key": room_key}


@app.get("/api/commands/{device_id}")
def get_next_command(device_id: str, user: Optional[str] = None):
    room_key = make_room_key(device_id, user)
    cmd = engine.pop_command(room_key)
    if cmd is None and room_key != device_id:
        cmd = engine.pop_command(device_id)
    return cmd


@app.post("/api/frame/{device_id}")
async def post_frame(device_id: str, request: Request, user: Optional[str] = None):
    body = await request.body()
    room_key = make_room_key(device_id, user)
    if body:
        engine.store_frame(room_key, body)
        await engine._broadcast_frame(room_key, body)
    return {"ok": True, "bytes": len(body)}


@app.get("/api/frame/{device_id}")
def get_frame(device_id: str, user: Optional[str] = None):
    room_key = make_room_key(device_id, user)
    frame = engine.get_frame(room_key) or engine.get_frame(device_id)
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