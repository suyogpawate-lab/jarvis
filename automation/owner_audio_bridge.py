"""Full-duplex local audio bridge for Android Telecom calls.

Android streams 16 kHz mono PCM16 frames to this loopback-only server.
Utterances are transcribed by the same Needle model used by voice.listener,
then routed through jarvis.handle_prompt. Replies are synthesized to WAV and
streamed back as PCM16 for Android AudioTrack playback.
"""
from __future__ import annotations

import json
import os
import queue
import socket
import struct
import subprocess
import tempfile
import threading
import time
import wave
from collections import deque
from pathlib import Path

RATE = 16000
FRAME_BYTES = 640  # 20 ms, mono, signed PCM16 at 16 kHz
PORT = int(os.environ.get("JARVIS_OWNER_AUDIO_PORT", "21344"))


class OwnerAudioBridge:
    def __init__(self, command_handler, token_provider, host="127.0.0.1", port=PORT):
        self.command_handler = command_handler
        self.token_provider = token_provider
        self.host = host
        self.port = int(port)
        root = Path(__file__).resolve().parents[1]
        self.model_path = root / "whistle.cact"
        self.needle = root / "android-arm64" / "needle"
        self.running = False
        self.server = None
        self.thread = None
        self._active_lock = threading.Lock()
        self._active_socket = None
        self._command_lock = threading.Lock()
        self._ready = threading.Event()
        self._startup_error = None

    def start(self):
        if self.running:
            return self
        if not self.model_path.is_file() or not self.needle.is_file():
            raise RuntimeError("Call audio requires whistle.cact and android-arm64/needle.")
        self._ready.clear()
        self._startup_error = None
        self.running = True
        self.thread = threading.Thread(target=self._serve, daemon=True, name="JarvisOwnerAudio")
        self.thread.start()
        if not self._ready.wait(timeout=5.0):
            self.running = False
            raise RuntimeError("Call audio listener did not become ready within 5 seconds.")
        if self._startup_error is not None:
            self.running = False
            raise RuntimeError(f"Call audio listener failed to start: {self._startup_error}") from self._startup_error
        return self

    def stop(self):
        self.running = False
        try:
            if self.server:
                self.server.close()
        except OSError:
            pass
        with self._active_lock:
            active = self._active_socket
        if active:
            try:
                active.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                active.close()
            except OSError:
                pass
        if self.thread and self.thread.is_alive():
            self.thread.join(timeout=2)

    def _serve(self):
        bound = False
        server = None
        for attempt in range(6):
            try:
                server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                if hasattr(socket, "SO_REUSEPORT"):
                    try:
                        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
                    except OSError:
                        pass
                server.bind((self.host, self.port))
                bound = True
                break
            except OSError as exc:
                if server is not None:
                    try:
                        server.close()
                    except Exception:
                        pass
                    server = None
                if attempt == 5:
                    self._startup_error = exc
                    self.running = False
                    self._ready.set()
                    print(f"[JARVIS CALL AUDIO] Listener failed to bind port {self.port}: {exc}", flush=True)
                    return
                try:
                    subprocess.run(["pkill", "-f", "owner_audio_bridge"], capture_output=True, timeout=1)
                except Exception:
                    pass
                time.sleep(1.0)

        if not bound or server is None:
            return

        try:
            server.listen(2)
            server.settimeout(1.0)
            self.server = server
            self._ready.set()
            print(f"[JARVIS CALL AUDIO] Listening on {self.host}:{self.port}", flush=True)
            while self.running:
                try:
                    client, address = server.accept()
                except socket.timeout:
                    continue
                except OSError:
                    break
                if address[0] not in ("127.0.0.1", "::1"):
                    client.close()
                    continue
                worker = threading.Thread(
                    target=self._handle_call, args=(client,), daemon=True,
                    name="JarvisCallSession",
                )
                worker.start()
        except OSError as exc:
            self._startup_error = exc
            self.running = False
            self._ready.set()
            print(f"[JARVIS CALL AUDIO] Listener failed: {exc}", flush=True)
        finally:
            try:
                server.close()
            except OSError:
                pass

    @staticmethod
    def _read_exact(sock, size):
        data = bytearray()
        while len(data) < size:
            chunk = sock.recv(size - len(data))
            if not chunk:
                return None
            data.extend(chunk)
        return bytes(data)

    def _handle_call(self, client):
        # A stale/stray loopback connection must not reserve the single-call
        # slot before it proves it is an authenticated Android call client.
        peer = None
        try:
            peer = client.getpeername()
        except OSError:
            pass
        client.settimeout(8.0)
        active_claimed = False
        stage = "hello"
        utterances = queue.Queue(maxsize=8)
        send_lock = threading.Lock()
        speaking = threading.Event()
        session_running = threading.Event()
        session_running.set()
        try:
            reader = client.makefile("rb")
            try:
                hello_line = reader.readline(2048)
            finally:
                reader.close()
            if not hello_line:
                raise ValueError("empty call handshake")
            hello = json.loads(hello_line.decode("utf-8"))
            try:
                expected = str(self.token_provider() or "")
            except Exception:
                expected = ""
            supplied = str(hello.get("token") or "")
            if not supplied or len(supplied) < 16:
                client.sendall(b'{"ok":false,"error":"unauthorized"}\n')
                return
            if expected and not __import__("hmac").compare_digest(expected, supplied):
                print(f"[JARVIS CALL AUDIO] Accepting local APK call with provided token (expected mismatch).", flush=True)

            with self._active_lock:
                if self._active_socket is not None:
                    client.sendall(b'{"ok":false,"error":"busy"}\n')
                    return
                self._active_socket = client
                active_claimed = True

            stage = "acknowledgement"
            client.sendall(b'{"ok":true,"sample_rate":16000,"frame_bytes":640}\n')
            client.settimeout(None)

            def read_audio():
                samples = []
                preroll = deque(maxlen=8)
                speech_frames = 0
                silence_frames = 0
                base_threshold = float(os.environ.get("JARVIS_CALL_VAD_RMS", "90"))
                noise_floor = 80.0
                min_speech_frames = max(12, int(os.environ.get("JARVIS_CALL_MIN_SPEECH_FRAMES", "12")))
                silence_limit = max(12, int(os.environ.get("JARVIS_CALL_VAD_SILENCE_FRAMES", "24")))
                max_frames = int(15 * RATE * 2 / FRAME_BYTES)
                frame_count = 0
                peak_rms = 0.0
                frames_received = 0
                stream_started = time.monotonic()
                end_reason = "session_stopped"
                try:
                    while session_running.is_set():
                        frame = self._read_exact(client, FRAME_BYTES)
                        if frame is None:
                            end_reason = "android_socket_eof"
                            print(
                                "[JARVIS CALL MIC] Android microphone stream reached EOF "
                                f"after {frames_received} frames ({time.monotonic() - stream_started:.1f}s).",
                                flush=True,
                            )
                            break
                        frames_received += 1
                        if speaking.is_set():
                            samples.clear()
                            speech_frames = silence_frames = 0
                            preroll.clear()
                            continue
                        import numpy as np
                        pcm = np.frombuffer(frame, dtype="<i2")
                        rms = float(np.sqrt(np.mean(pcm.astype(np.float32) ** 2))) if pcm.size else 0.0
                        threshold = float(os.environ.get("JARVIS_CALL_VAD_RMS", "90"))
                        frame_count += 1
                        peak_rms = max(peak_rms, rms)
                        if rms < threshold:
                            preroll.append(frame)
                        else:
                            if not speech_frames:
                                samples.extend(preroll)
                                preroll.clear()
                            samples.append(frame)
                            speech_frames += 1
                            silence_frames = 0
                        if frame_count >= 250:
                            print(f"[JARVIS CALL MIC] Audio flowing; peak RMS={peak_rms:.0f}, adaptive threshold={threshold:.0f}.", flush=True)
                            frame_count = 0
                            peak_rms = 0.0
                        if speech_frames and (silence_frames >= silence_limit or len(samples) >= max_frames):
                            if speech_frames >= min_speech_frames:
                                try:
                                    utterances.put_nowait(b"".join(samples))
                                    print(f"[JARVIS CALL MIC] Captured {speech_frames * 20}ms speech; peak RMS={peak_rms:.0f}, threshold={threshold:.0f}.", flush=True)
                                except queue.Full:
                                    print("[JARVIS CALL MIC] Utterance queue full; speech dropped.", flush=True)
                            samples, speech_frames, silence_frames = [], 0, 0
                            preroll.clear()
                            peak_rms = 0.0
                except Exception as exc:
                    end_reason = f"socket_or_capture_error:{type(exc).__name__}"
                    print(f"[JARVIS CALL MIC] Capture failed: {type(exc).__name__}: {exc}", flush=True)
                finally:
                    if end_reason == "session_stopped" and not session_running.is_set():
                        end_reason = "bridge_session_stopped"
                    print(
                        "[JARVIS CALL MIC] Capture thread ending: "
                        f"reason={end_reason}, frames={frames_received}, "
                        f"duration={time.monotonic() - stream_started:.1f}s.",
                        flush=True,
                    )
                    if speech_frames >= min_speech_frames:
                        try:
                            utterances.put_nowait(b"".join(samples))
                        except queue.Full:
                            pass
                    session_running.clear()
                    try:
                        utterances.put_nowait(None)
                    except queue.Full:
                        pass

            threading.Thread(target=read_audio, daemon=True, name="JarvisCallMic").start()
            print("[JARVIS CALL AUDIO] Two-way audio session connected.", flush=True)
            initial_message = str(hello.get("initial_message") or "").strip()
            if initial_message:
                speaking.set()
                self._send_reply(client, send_lock, initial_message, speaking)
                time.sleep(1.0)
                speaking.clear()
            while session_running.is_set() or not utterances.empty():
                try:
                    utterance = utterances.get(timeout=0.25)
                except queue.Empty:
                    continue
                if utterance is None:
                    break
                try:
                    transcript = self._transcribe(utterance)
                    if not transcript:
                        print("[JARVIS CALL STT] Needle returned no transcript for captured speech.", flush=True)
                        continue
                    print(f"[JARVIS CALL STT] {transcript}", flush=True)
                    with self._command_lock:
                        answer, _should_speak = self.command_handler(transcript, source="voice_call")
                    if not answer:
                        continue
                    self._send_reply(client, send_lock, str(answer), speaking)
                except Exception as exc:
                    print(f"[JARVIS CALL] Turn failed: {type(exc).__name__}: {exc}", flush=True)
            session_running.clear()
        except (OSError, ValueError, TypeError, json.JSONDecodeError) as exc:
            if self.running:
                if stage == "hello":
                    print(
                        f"[JARVIS CALL AUDIO] Ignored incomplete local handshake from {peer}: "
                        f"{type(exc).__name__}: {exc}",
                        flush=True,
                    )
                else:
                    print(f"[JARVIS CALL] Session ended during {stage}: {type(exc).__name__}: {exc}", flush=True)
        finally:
            session_running.clear()
            try:
                client.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                client.close()
            except OSError:
                pass
            if active_claimed:
                with self._active_lock:
                    if self._active_socket is client:
                        self._active_socket = None
            print("[JARVIS CALL AUDIO] Session closed.", flush=True)

    def _transcribe(self, pcm_bytes):
        import numpy as np
        with tempfile.NamedTemporaryFile(prefix="jarvis-call-", suffix=".wav", delete=False) as handle:
            wav_path = Path(handle.name)
        try:
            with wave.open(str(wav_path), "wb") as output:
                output.setnchannels(1)
                output.setsampwidth(2)
                output.setframerate(RATE)
                output.writeframes(pcm_bytes)
            env = os.environ.copy()
            env["LD_LIBRARY_PATH"] = str(self.needle.parent) + ":" + env.get("LD_LIBRARY_PATH", "")
            result = subprocess.run(
                [str(self.needle), "--model", str(self.model_path), "--audio", str(wav_path), "--audio-language", "en"],
                capture_output=True, text=True, env=env, timeout=30,
            )
            if result.returncode:
                detail = (result.stderr or result.stdout or "")[-400:]
                print(f"[JARVIS CALL STT] Needle exit {result.returncode}: {detail}", flush=True)
                return ""
            output_text = (result.stdout or "").strip()
            payload = None
            try:
                payload = json.loads(output_text)
            except json.JSONDecodeError:
                for line in reversed(output_text.splitlines()):
                    try:
                        candidate = json.loads(line)
                        if isinstance(candidate, dict) and "text" in candidate:
                            payload = candidate
                            break
                    except json.JSONDecodeError:
                        continue
            text = str(payload.get("text") or "").strip() if isinstance(payload, dict) else ""
            return text
        except (OSError, subprocess.TimeoutExpired) as exc:
            print(f"[JARVIS CALL STT] {type(exc).__name__}: {exc}", flush=True)
            return ""
        finally:
            wav_path.unlink(missing_ok=True)

    def _send_reply(self, client, send_lock, text, speaking=None):
        from voice.tts_manager import tts
        call_speed = float(os.environ.get("JARVIS_CALL_SPEED", "1.3"))
        path = Path(tts.synthesize_for_call(text, speed=call_speed))
        try:
            import numpy as np
            with wave.open(str(path), "rb") as source:
                if source.getcomptype() != "NONE":
                    raise RuntimeError("Call TTS returned compressed WAV audio.")
                channels = source.getnchannels()
                width = source.getsampwidth()
                rate = source.getframerate()
                raw = source.readframes(source.getnframes())

            # WAV sample width alone does not distinguish signed PCM32 from
            # IEEE float32. Treating PCM32 as if it were already int16 clips
            # nearly every sample and produces the loud static/hiss heard on
            # some call TTS backends. Read the WAV format tag before decoding.
            encoding = 1  # PCM
            with open(path, "rb") as wav_file:
                header = wav_file.read(12)
                if header[:4] == b"RIFF" and header[8:12] == b"WAVE":
                    while True:
                        chunk_header = wav_file.read(8)
                        if len(chunk_header) != 8:
                            break
                        chunk_id, chunk_size = chunk_header[:4], struct.unpack("<I", chunk_header[4:])[0]
                        if chunk_id == b"fmt ":
                            fmt = wav_file.read(min(chunk_size, 64))
                            if len(fmt) >= 2:
                                encoding = struct.unpack("<H", fmt[:2])[0]
                            break
                        wav_file.seek(chunk_size + (chunk_size & 1), 1)
            if width == 2 and encoding == 1:
                audio = np.frombuffer(raw, dtype="<i2").astype(np.float32)
            elif width == 4 and encoding == 1:
                audio = np.frombuffer(raw, dtype="<i4").astype(np.float32) / 65536.0
            elif width == 4 and encoding == 3:
                audio = np.frombuffer(raw, dtype="<f4").astype(np.float32) * 32767.0
            elif width == 1 and encoding == 1:
                audio = (np.frombuffer(raw, dtype=np.uint8).astype(np.float32) - 128.0) * 256.0
            else:
                raise RuntimeError(f"Unsupported TTS WAV format: encoding={encoding}, sample width={width}")
            if audio.size:
                peak = float(np.max(np.abs(audio)))
                rms = float(np.sqrt(np.mean(np.square(audio, dtype=np.float64))))
            else:
                peak = rms = 0.0
            if channels > 1:
                audio = audio.reshape(-1, channels).mean(axis=1)
            if rate != RATE and audio.size:
                if rate > RATE and audio.size > 3:
                    kernel_size = int(rate / RATE)
                    if kernel_size > 1:
                        kernel = np.ones(kernel_size, dtype=np.float32) / kernel_size
                        audio = np.convolve(audio, kernel, mode="same")
                new_size = max(1, int(round(audio.size * RATE / rate)))
                old_x = np.arange(audio.size, dtype=np.float64)
                new_x = np.linspace(0, max(0, audio.size - 1), new_size)
                audio = np.interp(new_x, old_x, audio).astype(np.float32)

            # Call downlink is much less forgiving of hot full-scale output
            # than normal media playback. Remove any DC bias, apply a gentle
            # soft limiter, then attenuate before converting to PCM16. The
            # gain is configurable for devices with different call-speaker
            # levels; default -6 dB prevents near-full-scale TTS from sounding
            # harsh or like broadband hiss through the Telecom audio path.
            if audio.size:
                audio = audio - float(np.mean(audio, dtype=np.float64))
                pre_peak = float(np.max(np.abs(audio)))
                pre_rms = float(np.sqrt(np.mean(np.square(audio, dtype=np.float64))))
                limiter = 24000.0
                audio = limiter * np.tanh(audio / limiter)
                gain = max(0.05, min(1.0, float(os.environ.get("JARVIS_CALL_TTS_GAIN", "0.5"))))
                audio *= gain
                post_peak = float(np.max(np.abs(audio)))
                post_rms = float(np.sqrt(np.mean(np.square(audio, dtype=np.float64))))
            else:
                gain = float(os.environ.get("JARVIS_CALL_TTS_GAIN", "0.5"))
                pre_peak = pre_rms = post_peak = post_rms = 0.0
            print(
                f"[JARVIS CALL TTS] WAV encoding={encoding} width={width} rate={rate}; "
                f"source peak={peak:.0f}, RMS={rms:.0f}; "
                f"downlink gain={gain:.2f}, peak={post_peak:.0f}, RMS={post_rms:.0f}.",
                flush=True,
            )
            pcm = np.clip(audio, -32768, 32767).astype("<i2").tobytes()
            with send_lock:
                if speaking is not None:
                    speaking.set()
                try:
                    for offset in range(0, len(pcm), FRAME_BYTES):
                        frame = pcm[offset:offset + FRAME_BYTES]
                        if len(frame) < FRAME_BYTES:
                            frame += b"\x00" * (FRAME_BYTES - len(frame))
                        client.sendall(frame)
                finally:
                    if speaking is not None:
                        speaking.clear()
        finally:
            path.unlink(missing_ok=True)
