class EngineSession:
    def __init__(self):
        self.active_connections = {}

    async def handle_connection(self, websocket, device_id: str):
        await websocket.accept()
        self.active_connections[device_id] = websocket
        try:
            while True:
                data = await websocket.receive_text()
                # Process WebRTC signaling frame or input coordinates
                await websocket.send_text(f"ACK: {data}")
        except Exception:
            del self.active_connections[device_id]
