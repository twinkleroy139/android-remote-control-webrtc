from fastapi import FastAPI, WebSocket
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from typing import Any, Dict, Optional
from core.engine import EngineSession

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
    model: Optional[str] = "Android"
    sdk: Optional[int] = None
    accessibility_enabled: Optional[bool] = False
    capture_running: Optional[bool] = False
    status: Optional[str] = "online"


class CommandPayload(BaseModel):
    device_id: str = "ANDROID_AGENT_01"
    command: Dict[str, Any]


@app.get("/health")
def health_check():
    return {"status": "ONLINE", "version": "1.0.0"}


@app.post("/api/heartbeat")
def post_heartbeat(payload: HeartbeatPayload):
    device = engine.record_heartbeat(payload.model_dump())
    return {"ok": True, "device": device}


@app.get("/api/devices/{device_id}")
def get_device_status(device_id: str):
    device = engine.devices.get(device_id)
    if not device:
        return {"online": False, "device_id": device_id}
    return {"online": True, "device": device}


@app.post("/api/command")
def post_command(req: CommandPayload):
    engine.enqueue_command(req.device_id, req.command)
    return {"queued": True, "device_id": req.device_id}


@app.get("/api/commands/{device_id}")
def get_next_command(device_id: str):
    return engine.pop_command(device_id)


@app.websocket("/ws/signal/{device_id}")
async def websocket_signaling(websocket: WebSocket, device_id: str):
    await engine.handle_connection(websocket, device_id)