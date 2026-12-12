"""
Secure LiveKit Token Server for KALL Android Assistant.

Generates short-lived WebRTC room tokens using LIVEKIT_API_KEY and LIVEKIT_API_SECRET
without ever exposing LiveKit secrets or Gemini API keys to the Android APK.
"""

import hmac
import json
import os
import re
import time

import jwt
from aiohttp import web
from dotenv import load_dotenv

load_dotenv()

ROOM_NAME_RE = re.compile(r"^[a-zA-Z0-9_-]{3,64}$")
PARTICIPANT_RE = re.compile(r"^[a-zA-Z0-9_.-]{2,64}$")

DEFAULT_GEMINI_LIVE_MODEL = "gemini-3.1-flash-live-preview"
ALLOWED_MODELS = {
    "gemini-3.1-flash-live-preview",
    "gemini-2.5-flash-native-audio-preview-12-2025",
    "google/gemini-3.8-live",
    "google/gemini-live",
    "gemini-live",
}
ALLOWED_VOICES = {
    "Aoede", "Charon", "Kore", "Fenrir", "Puck", "Leda", "Orus", "Zephyr"
}


def create_livekit_token(
    api_key: str,
    api_secret: str,
    room_name: str,
    identity: str,
    metadata: dict | None = None,
    ttl_seconds: int = 3600,
) -> str:
    """Create a signed LiveKit JWT access token (HS256)."""
    if not api_key or not api_secret:
        raise ValueError("LIVEKIT_API_KEY and LIVEKIT_API_SECRET must be configured on the backend.")
    if not ROOM_NAME_RE.match(room_name):
        raise ValueError("Invalid roomName. Use 3-64 alphanumeric, dash, or underscore characters.")
    if not PARTICIPANT_RE.match(identity):
        raise ValueError("Invalid participantName. Use 2-64 alphanumeric, dot, dash, or underscore characters.")

    clamped_ttl = max(60, min(int(ttl_seconds), 7200))
    now = int(time.time())
    payload = {
        "iss": api_key,
        "sub": identity,
        "nbf": now,
        "exp": now + clamped_ttl,
        "video": {
            "roomJoin": True,
            "room": room_name,
            "canPublish": True,
            "canSubscribe": True,
            "canPublishData": True,
        },
    }
    if metadata:
        payload["metadata"] = json.dumps(metadata)

    return jwt.encode(payload, api_secret, algorithm="HS256")


def is_authorized_request(auth_header: str, expected_token: str) -> bool:
    if not expected_token:
        return True
    expected_header = f"Bearer {expected_token}"
    return hmac.compare_digest(auth_header, expected_header)


async def handle_health(request: web.Request) -> web.Response:
    return web.json_response(
        {
            "status": "ok",
            "service": "kall-token-server",
            "geminiLiveModel": os.getenv("GEMINI_LIVE_MODEL", DEFAULT_GEMINI_LIVE_MODEL),
            "authRequired": bool(os.getenv("KALL_SERVER_AUTH_TOKEN", "").strip()),
            "livekitConfigured": bool(
                os.getenv("LIVEKIT_URL", "").strip()
                and os.getenv("LIVEKIT_API_KEY", "").strip()
                and os.getenv("LIVEKIT_API_SECRET", "").strip()
            ),
        }
    )


async def handle_token(request: web.Request) -> web.Response:
    expected_auth = os.getenv("KALL_SERVER_AUTH_TOKEN", "").strip()
    auth_header = request.headers.get("Authorization", "")
    if not is_authorized_request(auth_header, expected_auth):
        return web.json_response({"error": "Unauthorized"}, status=401)

    try:
        body = await request.json()
        if not isinstance(body, dict):
            return web.json_response({"error": "JSON object expected"}, status=400)
    except Exception:
        return web.json_response({"error": "Invalid JSON body"}, status=400)

    room_name = str(body.get("roomName", "kall-room-default")).strip()
    identity = str(body.get("participantName", f"kall-android-{int(time.time())}")).strip()
    user_name = str(body.get("userName", "Boss")).strip()[:40] or "Boss"
    personality = str(body.get("personality", "Assistant Mode")).strip()[:40] or "Assistant Mode"
    memory_block = str(body.get("memoryBlock", "")).strip()[:4000]

    default_model = os.getenv("GEMINI_LIVE_MODEL", DEFAULT_GEMINI_LIVE_MODEL).strip()
    requested_model = str(body.get("model", default_model)).strip()
    selected_model = requested_model if requested_model in ALLOWED_MODELS else default_model

    default_voice = os.getenv("GEMINI_VOICE", "Aoede").strip()
    requested_voice = str(body.get("voice", default_voice)).strip()
    selected_voice = requested_voice if requested_voice in ALLOWED_VOICES else default_voice

    api_key = os.getenv("LIVEKIT_API_KEY", "").strip()
    api_secret = os.getenv("LIVEKIT_API_SECRET", "").strip()
    livekit_url = os.getenv("LIVEKIT_URL", "").strip()

    if not livekit_url or not api_key or not api_secret:
        return web.json_response(
            {"error": "Server LiveKit credentials are not configured."},
            status=500,
        )

    try:
        token = create_livekit_token(
            api_key=api_key,
            api_secret=api_secret,
            room_name=room_name,
            identity=identity,
            metadata={
                "userName": user_name,
                "personality": personality,
                "memoryBlock": memory_block,
                "model": selected_model,
                "voice": selected_voice,
            },
        )
    except ValueError as e:
        return web.json_response({"error": str(e)}, status=400)

    return web.json_response(
        {
            "token": token,
            "livekitUrl": livekit_url,
            "roomName": room_name,
            "participantName": identity,
            "geminiLiveModel": selected_model,
            "voice": selected_voice,
        }
    )


def build_app() -> web.Application:
    app = web.Application(client_max_size=65536)
    app.router.add_get("/health", handle_health)
    app.router.add_post("/token", handle_token)
    return app


if __name__ == "__main__":
    host = os.getenv("TOKEN_SERVER_HOST", "0.0.0.0")
    port = int(os.getenv("PORT") or os.getenv("TOKEN_SERVER_PORT") or "8080")
    web.run_app(build_app(), host=host, port=port)
