"""PC check of watch_main.py: plays the Muse app's side of BLE pairing against the
vendored SDK, then checks the watch commands and the link.register message.

    pip install cryptography websockets==15.0.1 certifi
    python tools/test_watch_main.py

No network: the one API call pairing makes (fetch_vms) is stubbed.
"""

import json
import os
import queue
import sys
import tempfile
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app/src/main/python"))

if os.name == "nt":  # Android's Python has these POSIX modules; Windows does not.
    import types
    for _name in ("pwd", "fcntl"):
        sys.modules.setdefault(_name, types.ModuleType(_name))

import watch_main  # noqa: E402

STATE = tempfile.mkdtemp()
watch_main.setup(STATE)
Path(STATE, "sdk_token").write_text("mgst_" + "A" * 42 + "w")

from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ec  # noqa: E402
from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # noqa: E402

from musegadget import config, muse_api, pairing as P  # noqa: E402
from musegadget.ble_framing import ChunkAssembler, encode_chunks  # noqa: E402
from musegadget.link_client import encode_message, MAX_CONTROL_MESSAGE_BYTES  # noqa: E402


class FakeBridge:
    """What MuseService.Bridge does, minus the hardware."""

    def __init__(self):
        self.inbox = queue.Queue()
        self.assembler = ChunkAssembler()
        self.done = threading.Event()
        self.statuses = []

    def notify(self, packet):
        message = self.assembler.feed(bytes(packet))
        if message is not None:
            self.inbox.put(message)
        return True

    def mtu(self): return 185
    def disconnect(self, ms): pass
    def isOnline(self): return True
    def pairingDone(self): self.done.set()
    def status(self, text): self.statuses.append(text)
    def heartRate(self, ms): return 72
    def steps(self): return 4321
    def battery(self): return 88
    def charging(self): return False
    def ring(self, seconds): self.rang = seconds
    def setTimer(self, seconds, label): self.timer = (seconds, label); return 7
    def cancelTimers(self): return 2
    def location(self, ms): return "-23.55,-46.63,12,3"
    def showMessage(self, title, text): self.message = (title, text)
    def showImage(self, data, ms): self.image = (bytes(data), ms); return "" if data == b"nope" else "480x360"


def recv(bridge):
    raw = bridge.inbox.get(timeout=5)
    return json.loads(raw)


def write(session, obj):
    data = json.dumps(obj, separators=(",", ":")).encode()
    for packet in encode_chunks(data, 185):
        session.on_write(bytearray(packet))  # Kotlin passes a byte[]; bytes() must still work


def test_pairing():
    # Stub the token check against api.muse.ai.
    muse_api.fetch_vms_with_status = lambda token, root: ([{"vm_id": "vm1"}], 200)

    bridge = FakeBridge()
    session = watch_main.start_pairing(bridge)
    assert session.ble_name.startswith("MuseGadget") and len(session.ble_name) == 16
    assert session.has_sdk_token

    write(session, {"action": "get_device_info"})
    info = recv(bridge)
    assert info["type"] == "device_info" and info["pairing_protocol"] == 5, info
    assert info["node_id"].endswith(session.ble_name[-6:].lower())

    # Phone side of the v5 handshake.
    key = ec.generate_private_key(ec.SECP256R1())
    mobile_pub = key.public_key().public_bytes(serialization.Encoding.X962,
                                               serialization.PublicFormat.UncompressedPoint)
    mobile_nonce = os.urandom(16)
    write(session, {"action": "pairing_client_hello", "version": 5, "pairing_auth": "none",
                    "pairing_policy": "confirm_app", "mobile_pub": P.b64url_encode(mobile_pub),
                    "mobile_nonce": P.b64url_encode(mobile_nonce)})
    ready = recv(bridge)
    assert ready["type"] == "pairing_ready", ready
    device_pub = P.b64url_decode(ready["device_pub"])
    secret = key.exchange(ec.ECDH(), ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), device_pub))
    tx_key, rx_key, session_id = P.derive_session_keys(
        secret, mobile_nonce, P.b64url_decode(ready["device_nonce"]), P.b64url_decode(ready["transcript_hash"]))
    sid = P.b64url_encode(session_id)
    assert sid == ready["session_id"]
    counters = {"tx": 0, "rx": 0}

    def send_encrypted(obj):
        c = counters["tx"]
        sealed = AESGCM(tx_key).encrypt(P.record_nonce(0, c), json.dumps(obj).encode(), P.record_aad(sid, 0, c))
        write(session, {"action": "pairing_encrypted", "session_id": sid, "counter": str(c),
                        "ciphertext": P.b64url_encode(sealed[:-16]), "tag": P.b64url_encode(sealed[-16:])})
        counters["tx"] += 1

    def recv_encrypted():
        env = recv(bridge)
        c = int(env["counter"])
        assert c == counters["rx"], env
        counters["rx"] += 1
        plain = AESGCM(rx_key).decrypt(P.record_nonce(1, c),
                                       P.b64url_decode(env["ciphertext"]) + P.b64url_decode(env["tag"]),
                                       P.record_aad(sid, 1, c))
        return json.loads(plain)

    send_encrypted({"action": "pairing_client_finished"})
    confirmed = recv_encrypted()
    assert confirmed["status"] == "pairing_confirmed", confirmed
    assert confirmed["sdk_token"].startswith("mgst_")

    send_encrypted({"action": "wifi_scan"})
    scan = recv_encrypted()
    assert scan["networks"][0]["secure"] is False, scan

    send_encrypted({"action": "provision_v2", "ssid": "", "password": "", "access_token": "acc",
                    "refresh_token": "ref", "token_type": "device", "username": "me",
                    "api_url_v2": "https://api.muse.ai", "noise_host": "hatch.metaaivm.com"})
    seen = [recv_encrypted()["status"] for _ in range(3)]
    assert seen == ["wifi_connecting", "wifi_connected", "auth_ok"], seen
    assert bridge.done.wait(5)
    saved = config.load_json(config.PAIRING_FILE)
    assert saved["access_token"] == "acc" and saved["node_id"] == info["node_id"]
    assert watch_main.is_paired()
    session.stop()
    print("pairing: ok")


def test_commands_and_register():
    bridge = FakeBridge()
    ex = watch_main.WatchExecutor(bridge)
    assert ex.run("watch.heart_rate", {}) == {"ok": True, "payload": {"bpm": 72}}
    assert ex.run("watch.steps", {}) == {"ok": True, "payload": {"steps_today": 4321}}
    assert ex.run("watch.battery", {}) == {"ok": True, "payload": {"percent": 88, "charging": False}}
    assert not ex.run("system.run", {"command": "id"})["ok"]  # no shell on the watch
    bridge.heartRate = lambda ms: 0
    assert not ex.run("watch.heart_rate", {})["ok"]

    assert ex.run("watch.find", {}) == {"ok": True, "payload": {"ringing_seconds": 15}} and bridge.rang == 15
    assert ex.run("watch.timer", {"seconds": 600, "label": " chá "})["payload"] == {"timer_id": 7, "seconds": 600}
    assert bridge.timer == (600, "chá")
    assert ex.run("watch.timer_cancel", {})["payload"] == {"cancelled": 2}
    assert ex.run("watch.location", {})["payload"] == {
        "latitude": -23.55, "longitude": -46.63, "accuracy_m": 12, "age_s": 3}
    assert ex.run("watch.message", {"text": "Beber água"})["ok"] and bridge.message == ("", "Beber água")
    for bad in ({"seconds": "600"}, {"seconds": True}, {"seconds": 0}, {}):  # untrusted params
        result = ex.run("watch.timer", bad)
        assert not result["ok"] and "seconds" in result["error"], (bad, result)
    assert not ex.run("watch.find", {"seconds": 999})["ok"]
    assert not ex.run("watch.message", {"text": "  "})["ok"]
    assert not ex.run("watch.message", {"text": 5})["ok"]
    files = {"workspace/a b.jpg": b"\xff\xd8jpeg", "bad.txt": b"nope"}
    watch_main.read_vm_file = lambda path, limit: files[path]
    shown = ex.run("display.show_image", {"path": "workspace/a b.jpg"})
    assert shown["ok"] and shown["payload"]["width"] == 480 and bridge.image == (b"\xff\xd8jpeg", 8000), shown
    assert ex.run("display.show_image", {"path": "workspace/a b.jpg", "duration_ms": 5})["ok"]
    assert bridge.image[1] == 1000
    assert ex.run("display.show_image", {"path": "workspace/a b.jpg", "duration_ms": 0})["ok"] and bridge.image[1] == 0
    assert not ex.run("display.show_image", {"path": "bad.txt"})["ok"]
    assert not ex.run("display.show_image", {"path": " "})["ok"]
    assert not ex.run("display.show_image", {"path": "x", "duration_ms": 99_999})["ok"]
    assert watch_main.vm_file_path("/workspace/foto ação.jpg") == "/fs/raw/workspace/foto%20a%C3%A7%C3%A3o.jpg"
    bridge.location = lambda ms: ""
    assert not ex.run("watch.location", {})["ok"]

    service = watch_main.make_service(bridge)
    msg = service.describe().register_message("0" * 36)
    params = msg["params"]
    assert params["device_family"] == "gadget" and params["model_id"] == "galaxy-watch"
    assert set(params["commands_v2"]) == set(watch_main.COMMANDS) | {"device.guide"}
    assert len(encode_message(msg)) <= MAX_CONTROL_MESSAGE_BYTES
    print("commands + link.register: ok")


def test_ask_voice():
    import asyncio
    import io
    import wave

    pcm = b"\x01\x00" * 16000  # 1 s of 16 kHz audio
    with wave.open(io.BytesIO(watch_main.pcm_to_wav(pcm, 16000))) as w:
        assert (w.getnchannels(), w.getsampwidth(), w.getframerate(), w.getnframes()) == (1, 2, 16000, 16000)

    sent = {}

    class FakeSession:
        registered_at = 1.0

        async def send_voice(self, wav, device=None, output_modality=None):
            sent.update(wav=wav, device=device, modality=output_modality)
            return {"ok": True}

        async def stream_tts(self, message_id):
            for part in (b"ID3", message_id.encode()):
                yield part

    class FakeService:
        _current = FakeSession()

        async def _send_and_wait(self, session, send, session_id, wait_s):
            import musegadget.service as svc
            from musegadget.muse_turn import Reply
            turn = svc.MuseTurn(None)  # as send_and_wait does, in the caller's task
            for message_id in ("msg-1", "msg-2"):
                turn._replies[message_id] = Reply(message_id)
            result = await send()
            return {**result, "reply": "Seu relógio está com 88% de bateria."}

    loop = asyncio.new_event_loop()
    thread = threading.Thread(target=loop.run_forever, daemon=True)
    thread.start()
    watch_main._service, watch_main._loop = FakeService(), loop
    try:
        reply, ids = watch_main.ask_voice(bytearray(pcm), 16000)
        assert reply == "Seu relógio está com 88% de bateria." and ids == "msg-1\nmsg-2", (reply, ids)
        assert sent["device"] == "mcu-wearable" and sent["modality"] == "voice"
        assert sent["wav"].startswith(b"RIFF")
        class Sink:
            def __init__(self):
                self.data = b""
            def write(self, chunk):
                self.data += chunk
        sink = Sink()
        assert watch_main.stream_tts(ids, sink) == len(b"ID3msg-1ID3msg-2")
        assert sink.data == b"ID3msg-1ID3msg-2"
        watch_main._service = None
        try:
            watch_main.ask_voice(pcm, 16000)
            raise AssertionError("expected RuntimeError when not connected")
        except RuntimeError as exc:
            assert "conexão" in str(exc)
    finally:
        watch_main._service = watch_main._loop = None
        loop.call_soon_threadsafe(loop.stop)
    print("ask_voice: ok")


def test_avatar_download():
    import asyncio
    piece = watch_main.AVATAR_PIECE
    real_get, real_sleep = watch_main._get_raw, asyncio.sleep

    def run(clip, rendering):
        calls = []

        async def fake_get(session, path, start, end, service="gadget"):
            calls.append(start)
            if len(calls) <= rendering:
                return 202, b""
            if start >= len(clip):
                return 416, b""
            return 206, clip[start:end + 1]

        async def no_sleep(_):
            pass

        watch_main._get_raw, asyncio.sleep = fake_get, no_sleep
        try:
            return asyncio.run(watch_main._download(None, "/x")), calls
        finally:
            watch_main._get_raw, asyncio.sleep = real_get, real_sleep

    clip = bytes(range(256)) * (piece // 256) + b"tail"  # one full piece and a short one
    data, calls = run(clip, rendering=2)
    assert data == clip and calls == [0, 0, 0, piece], calls
    exact = b"x" * piece * 2  # ends exactly on a piece boundary: the server answers 416
    data, _ = run(exact, rendering=0)
    assert data == exact
    print("avatar download: ok")


def test_avatar_rendering_keeps_old():
    import asyncio

    class FakeSession:
        muse_name = "Muse"
        def _http_headers(self, extra=()):
            return []
        async def request(self, *a, **k):
            return {"ok": True, "status": 200, "response": {"name": "Muse", "updated_ms": 2}}

    with tempfile.TemporaryDirectory() as d:
        old = {"name": "Muse", "updated_ms": 1, "clips": {"idle": "x"}}
        Path(d, "avatar.json").write_text(json.dumps(old))
        try:
            asyncio.run(watch_main._sync_avatar(FakeSession(), d))
            raise AssertionError("expected RuntimeError while the new avatar renders")
        except RuntimeError as exc:
            assert "gerando" in str(exc)
        assert json.loads(Path(d, "avatar.json").read_text()) == old
    print("avatar rendering keeps old: ok")


test_pairing()
test_commands_and_register()
test_ask_voice()
test_avatar_download()
test_avatar_rendering_keeps_old()
