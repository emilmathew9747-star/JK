"""
KALL LiveKit Voice Agent powered by Google Gemini Live API.

Architecture:
  Android App -> LiveKit WebRTC -> LiveKit Agent -> Gemini Live API

Confirmed Model Notes:
- `gemini-3.5-flash` is NOT a Live speech-to-speech (`BidiGenerateContent`) model.
- Default confirmed Gemini Live model: `gemini-3.1-flash-live-preview` (via Google plugin).
- Also supports `gemini-2.5-flash-native-audio-preview-12-2025` (Google plugin) and
  `google/gemini-3.8-live` (when `LIVEKIT_USE_INFERENCE=true` via LiveKit Inference).
- Model ID and voice are configurable via env vars or validated participant metadata.

Dispatches validated Android automation commands over LiveKit Data Channel ("kall_command")
and awaits real execution results ("kall_result") before reporting to the user.
"""

import asyncio
import json
import logging
import os
import uuid
from typing import Any

from dotenv import load_dotenv
from livekit import rtc
from livekit.agents import (
    Agent,
    AgentSession,
    JobContext,
    RunContext,
    WorkerOptions,
    cli,
    function_tool,
    inference,
)
from livekit.plugins import google

load_dotenv()

logger = logging.getLogger("kall-agent")
logger.setLevel(logging.INFO)

DEFAULT_GEMINI_LIVE_MODEL = "gemini-3.1-flash-live-preview"
SUPPORTED_GOOGLE_LIVE_MODELS = {
    "gemini-3.1-flash-live-preview",
    "gemini-2.5-flash-native-audio-preview-12-2025",
    "gemini-live",
}
SUPPORTED_INFERENCE_LIVE_MODELS = {
    "google/gemini-3.8-live",
    "google/gemini-live",
    "google/gemini-3.8-live-extended-thinking",
    "google/gemini-4-live",
}
SUPPORTED_VOICES = {
    "Aoede", "Charon", "Kore", "Fenrir", "Puck", "Leda", "Orus", "Zephyr"
}
ALLOWED_CATEGORIES = {
    "general", "whatsapp", "youtube", "device_control", "screen_lock", "memory", "navigation"
}


def resolve_live_model(requested: str | None, use_inference: bool) -> str:
    candidate = (requested or "").strip()
    if use_inference:
        if candidate in SUPPORTED_INFERENCE_LIVE_MODELS:
            return candidate
        return "google/gemini-3.8-live"
    if candidate in SUPPORTED_GOOGLE_LIVE_MODELS:
        return candidate
    env_model = os.getenv("GEMINI_LIVE_MODEL", DEFAULT_GEMINI_LIVE_MODEL).strip()
    if env_model in SUPPORTED_GOOGLE_LIVE_MODELS:
        return env_model
    return DEFAULT_GEMINI_LIVE_MODEL


def resolve_voice(requested: str | None) -> str:
    candidate = (requested or "").strip()
    if candidate in SUPPORTED_VOICES:
        return candidate
    env_voice = os.getenv("GEMINI_VOICE", "Aoede").strip()
    return env_voice if env_voice in SUPPORTED_VOICES else "Aoede"


class AndroidCommandBridge:
    """Routes authorized tool commands to the connected Android participant and awaits real results."""

    def __init__(self, room: rtc.Room) -> None:
        self.room = room
        self.pending: dict[str, asyncio.Future[dict[str, Any]]] = {}
        self.latest_memory_block: str = ""
        self.on_memory_updated_callback = None

    def on_data_received(self, packet: rtc.DataPacket) -> None:
        try:
            payload = json.loads(packet.data.decode("utf-8"))
            if not isinstance(payload, dict):
                return
        except Exception:
            return

        if packet.topic == "kall_result":
            req_id = str(payload.get("id", "")).strip()
            fut = self.pending.pop(req_id, None)
            if fut and not fut.done():
                fut.set_result(payload)
        elif packet.topic == "kall_memory_sync":
            new_mem = str(payload.get("memoryBlock", "")).strip()[:4000]
            self.latest_memory_block = new_mem
            if self.on_memory_updated_callback:
                asyncio.create_task(self.on_memory_updated_callback(new_mem))

    async def execute(
        self,
        command: str,
        category: str = "general",
        timeout_sec: float = 18.0,
    ) -> str:
        clean_cmd = command.strip()
        if not clean_cmd:
            return "FAILED: Empty command received."
        if len(clean_cmd) > 500:
            return "FAILED: Command exceeds maximum allowed length."

        safe_category = category.strip().lower()
        if safe_category not in ALLOWED_CATEGORIES:
            safe_category = "general"

        req_id = uuid.uuid4().hex
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[dict[str, Any]] = loop.create_future()
        self.pending[req_id] = fut

        message = json.dumps(
            {
                "id": req_id,
                "command": clean_cmd,
                "category": safe_category,
            }
        ).encode("utf-8")

        try:
            await self.room.local_participant.publish_data(
                message,
                reliable=True,
                topic="kall_command",
            )
            result = await asyncio.wait_for(fut, timeout=timeout_sec)
            spoken = str(result.get("spokenText", "Command processed.")).strip()
            success = bool(result.get("success", False))
            action_summary = str(result.get("actionSummary", "")).strip()
            logger.info(
                "Android command '%s' [%s] -> success=%s, summary=%s, reply=%s",
                clean_cmd,
                safe_category,
                success,
                action_summary,
                spoken,
            )
            if not success:
                return f"ACTION_NOT_COMPLETED: {spoken}"
            return f"ACTION_SUCCEEDED: {spoken}"
        except asyncio.TimeoutError:
            self.pending.pop(req_id, None)
            logger.warning("Timed out waiting for Android execution: %s", clean_cmd)
            return "ACTION_NOT_COMPLETED: Android device did not respond in time. Please ensure KALL is active and connected."
        except Exception as exc:
            self.pending.pop(req_id, None)
            logger.exception("Failed dispatching Android command: %s", exc)
            return f"ACTION_NOT_COMPLETED: Failed to dispatch command to Android device: {exc}"


def build_instructions(user_name: str, personality: str, memory_block: str) -> str:
    mem_section = f"\n[Long-Term & Short-Term Memory]\n{memory_block}\n" if memory_block else ""
    return (
        f"You are KALL, an intelligent, fast, real-time personal AI assistant for {user_name}.\n"
        f"Personality mode: {personality}.\n"
        f"{mem_section}\n"
        "MANDATORY RULES:\n"
        "1. Distinguish carefully between normal conversation questions and actionable phone commands.\n"
        "   Answer general knowledge/chat questions directly in voice WITHOUT executing phone commands.\n"
        "2. Whenever the user asks to perform ANY Android phone action (open app/website, WhatsApp message/call, "
        "YouTube search/play/pause/resume/next/previous, brightness, volume, flashlight, Wi-Fi, Mobile Data, "
        "Bluetooth, Airplane mode, Auto-Rotate, Battery Saver, lock screen, battery/charging status, alarm/timer, "
        "read notifications, read screen, tap/scroll/type, or remember/recall/forget memory), IMMEDIATELY call "
        "`execute_android_command` with a clear natural-language command.\n"
        "3. When you just asked a confirmation question (e.g., WhatsApp 'Should I send this message?' or choosing "
        "between duplicate contacts or saving memory) and the user replies 'yes', 'no', 'cancel', or a contact choice, "
        "IMMEDIATELY call `execute_android_command` with their exact reply (e.g. 'yes' or 'no').\n"
        "4. Tool results are prefixed with ACTION_SUCCEEDED or ACTION_NOT_COMPLETED.\n"
        "   If the tool returns ACTION_NOT_COMPLETED, NEVER tell the user the action succeeded—clearly explain what "
        "happened or which permission/step is needed.\n"
        "5. For memory requests, you may also call `manage_memory` or `execute_android_command`.\n"
        "6. Keep spoken replies concise (1-2 crisp sentences), natural, and free of markdown symbols or emojis."
    )


class KallAssistant(Agent):
    def __init__(self, bridge: AndroidCommandBridge, instructions: str) -> None:
        super().__init__(instructions=instructions)
        self.bridge = bridge

    @function_tool()
    async def execute_android_command(
        self,
        context: RunContext,
        command: str,
        category: str = "general",
    ) -> str:
        """
        Execute a validated natural-language command on the user's Android phone and return the real verified result.
        category should be one of: general, whatsapp, youtube, device_control, screen_lock, memory, navigation.
        """
        return await self.bridge.execute(command, category=category)

    @function_tool()
    async def manage_memory(
        self,
        context: RunContext,
        action: str,
        key: str,
        value: str = "",
    ) -> str:
        """
        Save, recall, or forget a user-approved memory on the Android phone.
        action must be one of: save, recall, forget.
        """
        clean_action = action.strip().lower()
        clean_key = key.strip()
        clean_val = value.strip()
        if clean_action == "save":
            if not clean_key or not clean_val:
                return "ACTION_NOT_COMPLETED: Both key and value are required to save a memory."
            return await self.bridge.execute(
                f"remember that {clean_key} is {clean_val}",
                category="memory",
            )
        if clean_action == "recall":
            return await self.bridge.execute(
                f"what do you remember about {clean_key}".strip(),
                category="memory",
            )
        if clean_action == "forget":
            return await self.bridge.execute(
                f"forget memory {clean_key}".strip(),
                category="memory",
            )
        return "ACTION_NOT_COMPLETED: Unsupported memory action. Use save, recall, or forget."


async def entrypoint(ctx: JobContext) -> None:
    await ctx.connect()
    bridge = AndroidCommandBridge(ctx.room)
    ctx.room.on("data_received", bridge.on_data_received)

    if not ctx.room.remote_participants:
        try:
            await asyncio.wait_for(ctx.wait_for_participant(), timeout=8.0)
        except asyncio.TimeoutError:
            logger.warning("Timed out waiting for Android participant before reading metadata.")

    user_name = "Boss"
    personality = "Assistant Mode"
    memory_block = ""
    requested_model: str | None = None
    requested_voice: str | None = None

    for participant in ctx.room.remote_participants.values():
        if participant.metadata:
            try:
                meta = json.loads(participant.metadata)
                user_name = str(meta.get("userName", user_name)).strip()[:40] or "Boss"
                personality = str(meta.get("personality", personality)).strip()[:40] or "Assistant Mode"
                memory_block = str(meta.get("memoryBlock", memory_block)).strip()[:4000]
                requested_model = meta.get("model")
                requested_voice = meta.get("voice")
            except Exception as exc:
                logger.warning("Failed parsing participant metadata: %s", exc)

    use_inference = os.getenv("LIVEKIT_USE_INFERENCE", "false").strip().lower() == "true"
    model_id = resolve_live_model(requested_model, use_inference)
    voice_name = resolve_voice(requested_voice)

    logger.info(
        "Starting KALL LiveKit Agent (use_inference=%s, model=%s, voice=%s, participants=%d)",
        use_inference,
        model_id,
        voice_name,
        len(ctx.room.remote_participants),
    )

    if use_inference:
        llm = inference.RealtimeModel(
            model=model_id,
            voice=voice_name,
        )
    else:
        llm = google.realtime.RealtimeModel(
            model=model_id,
            voice=voice_name,
            temperature=0.7,
        )

    session = AgentSession(llm=llm)
    session.on("error", lambda ev: logger.error("KALL AgentSession error: %s", ev))
    instructions = build_instructions(user_name, personality, memory_block)
    assistant = KallAssistant(bridge=bridge, instructions=instructions)

    async def on_memory_updated(new_memory: str) -> None:
        try:
            updated = build_instructions(user_name, personality, new_memory)
            await assistant.update_instructions(updated)
            logger.info("Updated live agent instructions with synced memory (%d chars)", len(new_memory))
        except Exception as exc:
            logger.debug("Could not dynamically update agent instructions: %s", exc)

    bridge.on_memory_updated_callback = on_memory_updated

    await session.start(
        room=ctx.room,
        agent=assistant,
    )
    if "3.1" not in model_id:
        try:
            await asyncio.sleep(0.4)
            await session.generate_reply(
                instructions=f"Greet {user_name} briefly in one short sentence as KALL online via LiveKit."
            )
        except Exception as exc:
            logger.warning("Initial greeting skipped (%s)", exc)


if __name__ == "__main__":
    token_port = int(os.getenv("PORT") or os.getenv("TOKEN_SERVER_PORT") or "8080")
    agent_port = int(os.getenv("AGENT_PORT") or (8081 if token_port != 8081 else 8082))
    cli.run_app(WorkerOptions(entrypoint_fnc=entrypoint, port=agent_port))
