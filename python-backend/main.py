from fastapi import FastAPI, WebSocket
from fastapi.middleware.cors import CORSMiddleware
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

@app.get("/health")
def health_check():
    return {"status": "ONLINE", "version": "1.0.0"}

@app.websocket("/ws/signal/{device_id}")
async def websocket_signaling(websocket: WebSocket, device_id: str):
    await engine.handle_connection(websocket, device_id)
