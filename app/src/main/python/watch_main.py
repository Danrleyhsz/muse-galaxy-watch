"""Galaxy Watch glue for the Muse Gadget SDK (vendored unchanged in ./musegadget).

The SDK does pairing crypto, the Noise session and link.register. This file
only swaps in what Linux gets from BlueZ and the shell: the watch's BLE GATT
server (Kotlin, via ``bridge``) and commands backed by the watch's sensors.

``bridge`` is the Kotlin ``Bridge`` object (MuseService.kt).
"""

from __future__ import annotations

import asyncio
import logging
import os
import time
import weakref

log = logging.getLogger("musewatch")

HEART_RATE_WAIT_MS = 20_000
COMMAND_TIMEOUT_MS = 30_000
LOCATION_WAIT_MS = 20_000
FIND_DEFAULT_S, FIND_MAX_S = 15, 60
TIMER_MAX_S = 24 * 3600
MESSAGE_MAX_CHARS = 500
IMAGE_MAX_BYTES = 4 * 1024 * 1024
IMAGE_DEFAULT_MS, IMAGE_MAX_MS = 8_000, 60_000
IMAGE_WAIT_S = 50
MODEL_ID = "galaxy-watch"
MODEL_NAME = "Galaxy Watch (Wear OS)"
DISPLAY_NAME = "Galaxy Watch"
# Same label the Linux client offers when it is already online (network.py).
CURRENT_CONNECTION_LABEL = "Use current connection"

COMMANDS = {
    "watch.heart_rate": {
        "description": "Measure the wearer's current heart rate with the watch's optical sensor. "
                       "Takes up to 20 s; the watch must be on the wrist.",
        "required": {},
        "optional": {},
        "timeout_ms": COMMAND_TIMEOUT_MS,
    },
    "watch.steps": {
        "description": "Steps the wearer has walked today, counted by the watch.",
        "required": {},
        "optional": {},
    },
    "watch.battery": {
        "description": "The watch's battery level in percent and whether it is charging.",
        "required": {},
        "optional": {},
    },
    "watch.find": {
        "description": "Ring and vibrate the watch so the user can find it.",
        "required": {},
        "optional": {"seconds": {"type": "integer",
                                 "description": f"How long to ring, 1-{FIND_MAX_S}. Default {FIND_DEFAULT_S}."}},
    },
    "watch.timer": {
        "description": "Start a timer on the watch; when it ends the watch rings, vibrates and shows the label.",
        "required": {"seconds": {"type": "integer", "description": f"Duration in seconds, 1-{TIMER_MAX_S}."}},
        "optional": {"label": {"type": "string", "description": "Short text shown when it ends."}},
    },
    "watch.timer_cancel": {
        "description": "Cancel every timer running on the watch.",
        "required": {},
        "optional": {},
    },
    "watch.location": {
        "description": "The watch's current GPS position (latitude, longitude, accuracy in meters).",
        "required": {},
        "optional": {},
        "timeout_ms": COMMAND_TIMEOUT_MS,
    },
    "watch.message": {
        "description": "Show a text message on the user's wrist, with a vibration. "
                       "Text only: to show a picture use display.show_image.",
        "required": {"text": {"type": "string", "description": "The message."}},
        "optional": {"title": {"type": "string", "description": "Short title. Default: Muse."}},
    },
    # Same name and params as the official firmware's display.show_image (esp32/main/noise_control.cpp).
    "display.show_image": {
        "description": "Show a picture full screen on the watch, then go back. Use it whenever the user "
                       "wants to see a picture on the watch or wrist. This is how to show any "
                       "picture here, including one you make for the user: make or find it first, save it "
                       "on this VM as a JPEG or PNG of about 480x480 pixels (under 1 MB; smaller shows "
                       "sooner), and pass its path. The screen is round (the corners are cut off): keep "
                       "the subject in the middle. Replies once the picture is on screen.",
        "required": {"path": {"type": "string",
                              "description": "Path of the image on this VM, relative to the home folder, "
                                             "e.g. workspace/picture.jpg."}},
        "optional": {"duration_ms": {"type": "integer",
                                     "description": f"How long to show it: 1000 to {IMAGE_MAX_MS}, default "
                                                    f"{IMAGE_DEFAULT_MS}; 0 keeps it until a tap."}},
        "timeout_ms": 60_000,
    },
}

GUIDE = """# Galaxy Watch

A Samsung Galaxy Watch worn on the user's wrist, running Wear OS.

## Commands
- `watch.heart_rate`: live heart rate in bpm. Needs the watch on the wrist; takes up to 20 s.
- `watch.steps`: steps walked today.
- `watch.battery`: battery percent and charging state.
- `watch.find`: rings and vibrates the watch ("where is my watch?").
- `watch.timer` / `watch.timer_cancel`: timers that ring on the wrist. They do not survive a watch restart.
- `watch.location`: GPS position of the watch (so, of the user). Takes up to 20 s; less precise indoors.
- `watch.message`: shows a short message on the wrist with a vibration (reminders, notes).
- `display.show_image`: shows a picture from this VM full screen (round 480x480 screen).

## Limits
- Readings are from consumer sensors, not medical devices. Never use them to diagnose.
- `watch.steps` counts from the first time the watch app saw the step sensor today,
  so it can be lower than Samsung Health on the first day.
"""

_service = None
_loop: asyncio.AbstractEventLoop | None = None


def ok(payload: dict) -> dict:
    return {"ok": True, "payload": payload}


def error(message: str) -> dict:
    return {"ok": False, "error": message}


def _int_param(params: dict, key: str, low: int, high: int, default: int | None = None) -> int:
    """Muse's params are untrusted: the SDK checks types only in its own Executor."""
    value = params.get(key, default)
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        raise ValueError(f"{key} must be an integer from {low} to {high}")
    return value


def _str_param(params: dict, key: str, limit: int) -> str:
    value = params.get(key, "")
    if not isinstance(value, str):
        raise ValueError(f"{key} must be a string")
    return value.strip()[:limit]


def setup(state_dir: str) -> None:
    """Point the SDK at app storage and Android-usable CA roots. Call before anything else."""
    os.environ["MUSEGADGET_STATE_DIR"] = state_dir
    import certifi
    # Android's Python has no OpenSSL trust store; the SDK's tls.py honours SSL_CERT_FILE.
    os.environ["SSL_CERT_FILE"] = certifi.where()
    logging.basicConfig(level=logging.INFO, format="%(name)s %(levelname)s %(message)s")


class _StatusHandler(logging.Handler):
    """Shows the SDK's own progress lines (connecting, session ended...) on the watch."""

    def __init__(self, bridge) -> None:
        super().__init__(logging.INFO)
        self._bridge = bridge

    def emit(self, record: logging.LogRecord) -> None:
        try:
            self._bridge.status(record.getMessage()[:120])
        except Exception:
            pass


# -- Pairing -------------------------------------------------------------------

class BleTransport:
    """SetupController's transport over the Kotlin GATT server."""

    def __init__(self, bridge) -> None:
        self._bridge = bridge

    def send_packets(self, packets: list[bytes]) -> None:
        from musegadget.ble_framing import CHUNK_STAGGER_S
        for i, packet in enumerate(packets):
            if i:
                time.sleep(CHUNK_STAGGER_S)
            if not self._bridge.notify(packet):
                log.warning("BLE notify failed (%d of %d)", i + 1, len(packets))
                return

    def mtu(self) -> int:
        return int(self._bridge.mtu())

    def disconnect(self, delay: float) -> None:
        self._bridge.disconnect(int(delay * 1000))


class WatchNetwork:
    def __init__(self, bridge) -> None:
        self._bridge = bridge

    def is_online(self) -> bool:
        return bool(self._bridge.isOnline())

    def current_connection_entry(self) -> dict:
        # Open, so the app skips the password; the device ignores Wi-Fi credentials anyway.
        return {"ssid": CURRENT_CONNECTION_LABEL, "rssi": -40, "secure": False}


class Pairing:
    """One Bluetooth setup window. Kotlin feeds GATT writes and disconnects in."""

    def __init__(self, bridge) -> None:
        from musegadget import __version__, config, identity, pair, tls
        from musegadget.ble_setup import SetupController
        from musegadget.pairing import PairingSession

        tls.client_context()  # fail now, not after the phone has connected
        sdk_token = config.sdk_token()  # ValueError for a malformed token
        ident = identity.load_or_create()
        self.ble_name = ident.ble_name
        self.has_sdk_token = bool(sdk_token)
        session = PairingSession(
            node_id=ident.setup_node_id,
            device_id=ident.device_id,
            mac=ident.mac,
            firmware_version=__version__,
            sdk_token=sdk_token,
        )
        self._controller = SetupController(
            pairing=session,
            identity=ident,
            version=__version__,
            transport=BleTransport(bridge),
            network=WatchNetwork(bridge),
            provision=lambda creds, commit: pair._verify_and_save(
                creds, commit, sdk_token, ident.setup_node_id),
            on_complete=bridge.pairingDone,
        )
        self._controller.start()

    def on_write(self, data) -> None:
        # Kotlin hands a Java byte[]; bytes() gives unsigned values, which the framing needs.
        self._controller.on_write(bytes(data))

    def on_disconnect(self) -> None:
        self._controller.on_disconnect()

    def stop(self) -> None:
        self._controller.stop()


def start_pairing(bridge) -> Pairing:
    return Pairing(bridge)


def is_paired() -> bool:
    from musegadget import config
    return config.load_json(config.PAIRING_FILE) is not None


# -- Gadget service --------------------------------------------------------------

class WatchExecutor:
    """Stands in for the SDK's Executor: watch sensors instead of shell and file commands."""

    def __init__(self, bridge) -> None:
        self._bridge = bridge

    def specs(self, **_metadata) -> dict:
        return dict(COMMANDS)

    def run(self, command: str, params: dict, timeout_ms: int | None = None) -> dict:
        try:
            if command == "watch.heart_rate":
                bpm = int(self._bridge.heartRate(HEART_RATE_WAIT_MS))
                if bpm < 0:
                    return error("this watch has no heart rate sensor, or permission was denied")
                if bpm == 0:
                    return error("no reading; make sure the watch is snug on the wrist and try again")
                return ok({"bpm": bpm})
            if command == "watch.steps":
                steps = int(self._bridge.steps())
                if steps < 0:
                    return error("step count not available yet (permission denied or no step yet today)")
                return ok({"steps_today": steps})
            if command == "watch.battery":
                return ok({"percent": int(self._bridge.battery()),
                           "charging": bool(self._bridge.charging())})
            if command == "watch.find":
                seconds = _int_param(params, "seconds", 1, FIND_MAX_S, FIND_DEFAULT_S)
                self._bridge.ring(seconds)
                return ok({"ringing_seconds": seconds})
            if command == "watch.timer":
                seconds = _int_param(params, "seconds", 1, TIMER_MAX_S)
                label = _str_param(params, "label", 80)
                return ok({"timer_id": int(self._bridge.setTimer(seconds, label)), "seconds": seconds})
            if command == "watch.timer_cancel":
                return ok({"cancelled": int(self._bridge.cancelTimers())})
            if command == "watch.location":
                fix = str(self._bridge.location(LOCATION_WAIT_MS))
                if not fix:
                    return error("no location: permission denied, location off, or no GPS fix")
                lat, lon, accuracy, age = fix.split(",")
                return ok({"latitude": float(lat), "longitude": float(lon),
                           "accuracy_m": int(accuracy), "age_s": int(age)})
            if command == "watch.message":
                text = _str_param(params, "text", MESSAGE_MAX_CHARS)
                if not text:
                    return error("text is empty")
                self._bridge.showMessage(_str_param(params, "title", 60), text)
                return ok({"shown": True})
            if command == "display.show_image":
                path = _str_param(params, "path", 1024)
                if not path:
                    raise ValueError("path is required")
                ms = _int_param(params, "duration_ms", 0, IMAGE_MAX_MS, IMAGE_DEFAULT_MS)
                ms = max(ms, 1000) if ms else 0
                started = time.monotonic()
                data = read_vm_file(path, IMAGE_MAX_BYTES)
                size = str(self._bridge.showImage(data, ms))
                if not size:
                    return error("not an image the watch can decode: send a JPEG or PNG")
                width, height = size.split("x")
                return ok({"shown": True, "width": int(width), "height": int(height), "bytes": len(data),
                           "download_ms": int((time.monotonic() - started) * 1000)})
        except ValueError as exc:
            return error(str(exc))
        except Exception as exc:
            log.exception("%s failed", command)
            return error(f"{type(exc).__name__}: {exc}")
        return error(f"unsupported command: {command}")


def make_service(bridge):
    from musegadget import config, identity
    from musegadget.service import Service

    return Service(
        identity=identity.load_or_create(),
        executor=WatchExecutor(bridge),
        sdk_token=config.sdk_token(),
        display_name=DISPLAY_NAME,
        model_id=MODEL_ID,
        model_name=MODEL_NAME,
        guide=GUIDE,
    )


def run_service(bridge) -> None:
    """Keep the watch connected to Muse until stop_service(). Blocks; run on its own thread."""
    global _service, _loop
    handler = _StatusHandler(bridge)
    logging.getLogger("musegadget").addHandler(handler)
    _loop = asyncio.new_event_loop()
    try:
        _service = make_service(bridge)
        _loop.run_until_complete(_service.run())
    finally:
        logging.getLogger("musegadget").removeHandler(handler)
        _loop.close()
        _service = _loop = None


ASK_WAIT_S = 90


def pcm_to_wav(pcm: bytes, sample_rate: int) -> bytes:
    """16-bit mono PCM from the watch microphone, wrapped as WAV for send_voice."""
    import io
    import wave
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sample_rate)
        w.writeframes(pcm)
    return out.getvalue()


def _live():
    """(service, loop, session) of the registered Muse session, or RuntimeError."""
    service, loop = _service, _loop
    session = service._current if service is not None else None
    if loop is None or session is None or session.registered_at is None:
        raise RuntimeError("Sem conexão com a Muse")
    return service, loop, session


def connected() -> bool:
    try:
        _live()
        return True
    except RuntimeError:
        return False


def muse_name() -> str:
    try:
        return _live()[2].muse_name or ""
    except RuntimeError:
        return ""


# -- Avatar: the user's own Muse clips, from the Gadget API -----------------

IDENTITY_PATH = "/api/gadget/identity"
# Square clips; "call_idle" is the full-body one Muse shows on call screens.
AVATAR_CLIPS = ("waking", "idle", "working", "connecting", "making_something",
                "waiting_for_subagents", "milestone_level_up", "call_idle")
AVATAR_PIECE = 512 * 1024  # under the SDK's 1 MiB buffered-response cap
AVATAR_RENDER_TRIES = 30   # 202 = Muse is still rendering the clip


async def _get_raw(session, path: str, start: int, end: int, service: str = "gadget") -> tuple[int, bytes]:
    # The SDK's request() decodes JSON, so video bytes need the raw response.
    from musegadget.link_client import _Request
    from musegadget.noise import Header
    request = _Request(asyncio.get_running_loop().create_future())
    stream_id = None

    def encrypt():
        nonlocal stream_id
        encrypted = session._transport.encrypt_http_request(
            "GET", path, b"", service=service,
            headers=session._http_headers([Header("range", f"bytes={start}-{end}")]))
        stream_id = encrypted.stream_id
        session._requests[stream_id] = request
        return encrypted

    try:
        await session._send_encrypted(encrypt)
        return await asyncio.wait_for(request.done, 60)
    finally:
        if stream_id is not None:
            session._requests.pop(stream_id, None)


async def _download(session, path: str, service: str = "gadget", max_bytes: int | None = None) -> bytes:
    data, waits = bytearray(), 0
    while True:
        if max_bytes is not None and len(data) > max_bytes:
            raise RuntimeError(f"file is over {max_bytes // (1024 * 1024)} MB")
        status, body = await _get_raw(session, path, len(data), len(data) + AVATAR_PIECE - 1, service)
        if status == 202:
            waits += 1
            if waits > AVATAR_RENDER_TRIES:
                raise RuntimeError("a Muse ainda está gerando o avatar")
            await asyncio.sleep(2)
            continue
        if status == 416 and data:  # size was an exact multiple of the piece
            return bytes(data)
        if status not in (200, 206):
            raise RuntimeError(f"{path}: HTTP {status}")
        data += body
        if status == 200 or len(body) < AVATAR_PIECE:
            return bytes(data)


def _read_json(path: str) -> dict:
    import json
    try:
        with open(path, encoding="utf-8") as f:
            value = json.load(f)
        return value if isinstance(value, dict) else {}
    except (OSError, ValueError):
        return {}


def _write_atomic(path: str, data: bytes) -> None:
    with open(path + ".part", "wb") as f:
        f.write(data)
    os.replace(path + ".part", path)


async def _sync_avatar(session, cache_dir: str) -> dict:
    import json
    reply = await session.request("GET", IDENTITY_PATH, headers=session._http_headers(),
                                  service="gadget")
    identity = reply["response"]
    if isinstance(identity, dict) and isinstance(identity.get("result"), dict):
        identity = identity["result"]
    if not reply["ok"] or not isinstance(identity, dict):
        raise RuntimeError(f"identidade: HTTP {reply['status']}")
    avatar = identity.get("avatar") if isinstance(identity.get("avatar"), dict) else {}
    variants = avatar.get("video_variants") if isinstance(avatar.get("video_variants"), dict) else {}
    os.makedirs(cache_dir, exist_ok=True)
    # Kept for reference: which clip variants (sizes, poses) Muse offers this avatar.
    _write_atomic(os.path.join(cache_dir, "identity.json"), json.dumps(identity, indent=1).encode("utf-8"))
    manifest_path = os.path.join(cache_dir, "avatar.json")
    old = _read_json(manifest_path)
    same = old.get("updated_ms") == identity.get("updated_ms") and "light" in old
    changed = not same
    urls = {}
    light = []  # clips on a white backdrop: the watch keys the white out
    calls = avatar.get("call_idle_videos") if isinstance(avatar.get("call_idle_videos"), dict) else {}
    for name in AVATAR_CLIPS:
        variant = calls if name == "call_idle" else variants.get(name)
        # Dark suits the OLED; some avatars come only in light.
        url = (variant.get("dark") or variant.get("light")) if isinstance(variant, dict) else None
        if isinstance(url, str) and url.startswith(IDENTITY_PATH + "/"):
            urls[name] = url
            if not variant.get("dark"):
                light.append(name)
    if "idle" not in urls:
        # A freshly changed avatar comes without clips while Muse renders it: keep the old one.
        log.info("avatar sem vídeos ainda (chaves: %s)", sorted(avatar))
        raise RuntimeError("a Muse ainda está gerando o avatar novo")
    clips = {}
    for name, url in urls.items():
        file = os.path.join(cache_dir, name + ".mp4")
        if not (same and os.path.exists(file)):
            _write_atomic(file, await _download(session, url))
            changed = True
        clips[name] = file
    manifest = {
        "name": identity.get("name") or session.muse_name or "",
        "color": avatar.get("chat_theme_color") or "",
        "updated_ms": identity.get("updated_ms"),
        "clips": clips,
        "light": [name for name in light if name in clips],
    }
    if changed:
        _write_atomic(manifest_path, json.dumps(manifest).encode("utf-8"))
    return {**manifest, "changed": changed}


def vm_file_path(path: str) -> str:
    """The VM's file API route for a path (as the firmware's image_fetch.c builds it)."""
    from urllib.parse import quote
    return "/fs/raw/" + quote(path.lstrip("/"), safe="/")


def read_vm_file(path: str, max_bytes: int) -> bytes:
    """A file from Muse's computer, over the encrypted link (no public URL needed). Blocks."""
    _, loop, session = _live()
    data = asyncio.run_coroutine_threadsafe(
        _download(session, vm_file_path(path), "daemon", max_bytes), loop).result(IMAGE_WAIT_S)
    if len(data) > max_bytes:
        raise RuntimeError(f"file is over {max_bytes // (1024 * 1024)} MB")
    return data


def sync_avatar(cache_dir: str) -> bool:
    """Refresh <cache_dir>/avatar.json and its clips from Muse; True if anything changed.

    Blocks; call off the UI thread.
    """
    _, loop, session = _live()
    return asyncio.run_coroutine_threadsafe(
        _sync_avatar(session, cache_dir), loop).result(300)["changed"]


_reply_turns = weakref.WeakKeyDictionary()  # task -> the MuseTurn send_and_wait made in it


_progress = None  # the Kotlin listener of the request in flight: heard(text), status(code, text)


def _user_text(payload) -> str:
    """The user's own words in a message.user event (Muse transcribes voice notes)."""
    if not isinstance(payload, dict):
        return ""
    for key in ("display_text", "text", "transcript", "content"):
        value = payload.get(key)
        if isinstance(value, str) and value.strip():
            # A voice note's text ends with a "[file:audio/wav …]" line: only the words go on screen.
            words = [line for line in value.splitlines() if not line.startswith("[file:")]
            return chr(10).join(words).strip()
        if isinstance(value, list):  # content items
            texts = [item.get("text") for item in value if isinstance(item, dict)
                     and item.get("type") in ("text", "transcript") and isinstance(item.get("text"), str)]
            if any(texts):
                return " ".join(t for t in texts if t).strip()
        if isinstance(value, dict) and isinstance(value.get("messages"), list):
            for message in reversed(value["messages"]):
                if isinstance(message, dict) and message.get("role") == "user":
                    text = _user_text(message)
                    if text:
                        return text
    return ""


def _report(method: str, *args) -> None:
    sink = _progress
    if sink is not None:
        try:
            getattr(sink, method)(*args)
        except Exception:  # the screen is only a viewer; never break the request over it
            log.exception("progress %s failed", method)


def _track_reply_turns() -> None:
    """Remember each request's MuseTurn (TTS needs its ids) and pass its progress to the screen:
    the user's transcribed words and Muse's activity statuses ("Verificando batimento")."""
    import musegadget.service as svc
    if getattr(svc.MuseTurn, "_watch_tracked", False):
        return
    real = svc.MuseTurn

    def tracked(*args, **kwargs):
        turn = real(*args, **kwargs)
        _reply_turns[asyncio.current_task()] = turn
        return turn
    tracked._watch_tracked = True
    svc.MuseTurn = tracked

    real_take = svc._ReplyReader.take

    def take(self, event):
        payload = event.get("payload") if isinstance(event.get("payload"), dict) else {}
        # What Muse is doing for this request ("Sharing location"); statuses without a
        # message id are about the agent in general ("online").
        if event.get("event") == "agent.status" and payload.get("message_id"):
            text = payload.get("activity_text")
            if isinstance(text, str) and text.strip():
                _report("status", str(payload.get("activity_code") or ""), text.strip()[:80])
        if event.get("event") == "message.user" and not getattr(self, "_watch_heard", False):
            text = _user_text(event.get("payload"))
            if text:
                self._watch_heard = True
                _report("heard", text)
        return real_take(self, event)
    svc._ReplyReader.take = take


def _ask(send, progress) -> list:
    """Send with send(), wait for Muse; return [reply text, reply message ids joined by newlines]."""
    global _progress
    service, loop, session = _live()
    _track_reply_turns()

    async def ask():
        result = await service._send_and_wait(session, send, None, ASK_WAIT_S)
        turn = _reply_turns.pop(asyncio.current_task(), None)
        return result, list(turn.replies) if turn is not None else []

    _progress = progress
    try:
        result, ids = asyncio.run_coroutine_threadsafe(ask(), loop).result(ASK_WAIT_S + 15)
    finally:
        _progress = None
    if not result.get("ok"):
        raise RuntimeError(str(result.get("error") or "a Muse recusou a mensagem"))
    reply = result.get("reply")
    if reply is None:
        raise RuntimeError(f"Sem resposta da Muse ({result.get('detail', 'tempo esgotado')})")
    return [reply or "(a Muse respondeu sem texto)", chr(10).join(ids)]


def ask_voice(pcm, sample_rate: int, progress=None) -> list:
    """Send a voice note to Muse; return [reply text, reply message ids joined by newlines].

    Blocks; call off the UI thread. The ids go to stream_tts() for Muse's own voice.
    Raises RuntimeError with a short message the watch can show.
    """
    _, _, session = _live()
    wav = pcm_to_wav(bytes(pcm), int(sample_rate))
    # mcu-wearable asks Muse for short plain sentences, which fit the watch screen;
    # voice modality is what the TTS endpoint needs to speak the reply.
    return _ask(lambda: session.send_voice(wav, device="mcu-wearable", output_modality="voice"), progress)


def ask_text(text: str, progress=None) -> list:
    """Send typed text; same answer as ask_voice(). Typed questions get a text-only reply."""
    _, _, session = _live()
    text = str(text).strip()[:MESSAGE_MAX_CHARS]
    if not text:
        raise RuntimeError("Mensagem vazia")
    return _ask(lambda: session.send_chat(text, device="mcu-wearable"), progress)


TTS_WAIT_S = 60


def stream_tts(message_ids: str, sink) -> int:
    """Pass Muse's spoken MP3 for these reply ids (newline-separated) to sink.write(bytes)
    as it arrives; return the byte count. Blocks. ``sink`` is the Kotlin StreamingVoice.
    """
    _, loop, session = _live()

    async def fetch():
        total = 0
        for message_id in filter(None, message_ids.splitlines()):
            async for chunk in session.stream_tts(message_id):
                sink.write(chunk)
                total += len(chunk)
        return total

    total = asyncio.run_coroutine_threadsafe(fetch(), loop).result(TTS_WAIT_S)
    if not total:
        raise RuntimeError("a Muse não mandou áudio")
    return total


def stop_service() -> None:
    if _service is not None and _loop is not None:
        _loop.call_soon_threadsafe(_service.stop)


# -- Hey Muse ------------------------------------------------------------------

_hotword = None


def hotword_start(library_path: str) -> None:
    """Load the SDK's native Hey Muse detector (libmuse_wakeword.so from jniLibs)."""
    global _hotword
    if _hotword is None:
        os.environ["MUSE_WAKEWORD_LIBRARY"] = library_path
        from musegadget.wakeword import WakeWordDetector
        _hotword = WakeWordDetector()


def hotword_reset() -> None:
    _hotword.reset()


def hotword_feed(pcm) -> bool:
    """16 kHz mono s16le chunk; True when "Hey Muse" was heard."""
    return _hotword.feed(bytes(pcm))
