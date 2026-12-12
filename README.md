# KALL Voice Assistant (Android + LiveKit + Gemini Live)

An upgraded real-time voice assistant and Android automation app built on:

**Android App (LiveKit Android SDK WebRTC) → LiveKit Server → Python LiveKit Agent → Google Gemini Live API**

---

## Verified Gemini Live Model Configuration

- `gemini-3.5-flash` was verified against Google Gemini API and LiveKit Google plugin documentation and **is not** a Live speech-to-speech (`BidiGenerateContent`) model.
- KALL defaults to the verified compatible Gemini Live model **`gemini-3.1-flash-live-preview`** (configured across `GeminiConstants.LIVEKIT_DEFAULT_MODEL` on Android and `DEFAULT_GEMINI_LIVE_MODEL` in `backend/agent.py` & `backend/token_server.py`).
- Additional verified configurable options:
  - `gemini-2.5-flash-native-audio-preview-12-2025` (Google RealtimeModel plugin)
  - `google/gemini-3.8-live` (via LiveKit Inference when `LIVEKIT_USE_INFERENCE=true` on the backend)

---

## Key Features & Architecture

1. **LiveKit WebRTC Real-Time Voice (`LiveKitSessionManager` + `LiveKitTokenClient`)**:
   - Low-latency bidirectional WebRTC audio streaming with barge-in / voice interruption support, turn detection, audio-level telemetry for the animated Orb, network loss/recovery handling, and agent status indicators.
   - Secure short-lived room JWT generation via `backend/token_server.py`. LiveKit API secrets and Gemini API keys remain on the backend.
2. **Closed-Loop Android Automation (`CommandEngine`, `KallAccessibilityService`, `DeviceControlManager`, `WhatsAppManager`, `YouTubeAutomationManager`)**:
   - Gemini Live calls `execute_android_command` on the Python LiveKit agent (`backend/agent.py`), which forwards structured commands over the reliable `kall_command` data channel and waits for verified `kall_result` execution feedback (`ACTION_SUCCEEDED` / `ACTION_NOT_COMPLETED`).
   - **WhatsApp**: Resolves contacts cleanly, handles duplicate matches, enforces voice confirmation before sending (configurable), and uses `KallAccessibilityService.clickWhatsAppSendButton()` to verify whether Send was actually tapped instead of claiming false success.
   - **Screen Lock**: Uses `DevicePolicyManager.lockNow()` (via `KallDeviceAdminReceiver`) first, falls back to `GLOBAL_ACTION_LOCK_SCREEN` (Accessibility on Android 9+), and prompts setup cleanly if neither is active.
   - **YouTube & Media**: Real YouTube Data API v3 search, bottom-sheet selection, video playback, and hardware media key controls (play, pause, resume, next/previous video, stop).
   - **System Controls**: Volume, brightness (auto-switches manual mode when needed), flashlight, Battery Saver/Wi-Fi/Mobile Data/Bluetooth/Airplane mode with truthful Android OS restriction handling.
3. **Hands-Free Background Mode (`HandsFreeService`)**:
   - Foreground microphone service (`foregroundServiceType="microphone"`), wake-word detection (`"Hey Kall"`), `AudioFocusRequest`, network recovery, Start/Stop/Pause/Resume controls, and persistent notification.
4. **Encrypted Short-Term & Long-Term Memory (`MemoryManager`, `KallMemoryDbHelper`, `MemoryActivity`)**:
   - AES-GCM encrypted SQLite storage for personal facts, search/recall/forget commands, secret blocking (never saves passwords/OTPs/API keys), and live `kall_memory_sync` updates to active LiveKit sessions.
5. **KALL Permission Center (`SettingsActivity`)**:
   - Dedicated section showing live status badges (`Enabled`, `Not enabled`, `Permission required`, `Setup incomplete`), plain-English purposes, and system settings/permission buttons for Microphone, Notifications, Contacts, Device Admin, Accessibility, Background Service, Battery Optimization, Camera, Bluetooth, Modify System Settings, Do Not Disturb, and Notification Listener.

---

## Backend Setup (`backend/`)

1. Configure environment variables (`backend/.env` based on `backend/.env.example`):
   - `LIVEKIT_URL`
   - `LIVEKIT_API_KEY`
   - `LIVEKIT_API_SECRET`
   - `GOOGLE_API_KEY` (or `LIVEKIT_USE_INFERENCE=true`)
   - `KALL_SERVER_AUTH_TOKEN`
   - Optional: `GEMINI_LIVE_MODEL=gemini-3.1-flash-live-preview`, `KALL_DEFAULT_VOICE=Aoede`
2. Run the Python token server and LiveKit agent:
   ```bash
   cd backend
   python3 -m venv .venv && source .venv/bin/activate
   pip install -r requirements.txt
   python token_server.py &
   python agent.py start
   ```

---

## Building & Running Android App

1. Run unit and Robolectric tests:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ```
2. Build debug APK:
   ```bash
   ./gradlew :app:assembleDebug
   ```
   Output APK: `app/build/outputs/apk/debug/app-debug.apk`
3. In the app: **Settings → LiveKit Backend** → enter your HTTPS token server URL (and `KALL_SERVER_AUTH_TOKEN` if configured) → **Test Backend Connection** → **Save** → tap the Orb power button to connect.
