"""Provider-neutral, punctuation-aware JARVIS speech queue."""
import os
import queue
import subprocess
import tempfile
import threading
import time
import traceback
import wave
from pathlib import Path

from voice.tts import speak as edge_speak, interrupt as edge_interrupt
from voice.text_chunking import chunk_text, phonon_chunk_text
from voice.spoken import to_speakable

_ABBREVIATIONS = {"mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "st.", "vs.", "etc.", "e.g.", "i.e.", "no.", "fig.", "approx.", "inc.", "ltd.", "co.", "u.s.", "u.k.", "a.m.", "p.m."}


def _normal_kokoro_voice():
    """Resolve the ordinary Kokoro voice, ignoring the former whisper default."""
    configured = os.environ.get("JARVIS_KOKORO_NORMAL_VOICE", "").strip()
    if configured:
        return configured
    legacy = os.environ.get("JARVIS_KOKORO_VOICE", "").strip()
    return legacy if legacy and legacy != "jarvis_whisper" else "am_eric"


def _mpv_raw_audio_command(sample_width: int, sample_rate: int, channels: int) -> list[str]:
    """Build a deterministic Termux playback command, ignoring user mpv.conf overrides."""
    formats = {1: "u8", 2: "s16le", 3: "s24le", 4: "s32le"}
    audio_format = formats.get(int(sample_width))
    if audio_format is None:
        raise RuntimeError(f"Unsupported PCM sample width: {sample_width} bytes")
    return [
        "mpv", "--no-config", "--no-video", "--no-terminal", "--really-quiet",
        "--volume=100", "--demuxer=rawaudio",
        f"--demuxer-rawaudio-format={audio_format}",
        f"--demuxer-rawaudio-rate={int(sample_rate)}",
        f"--demuxer-rawaudio-channels={int(channels)}",
        "-",
    ]


def _provider():
    value = os.environ.get("JARVIS_TTS_PROVIDER", "").strip().lower()
    if value:
        return value
    try:
        from jarvis_env import parse_env_line
        env_path = Path(__file__).resolve().parents[1] / ".env"
        for line in env_path.read_text(encoding="utf-8").splitlines():
            parsed = parse_env_line(line)
            if parsed and parsed[0] == "JARVIS_TTS_PROVIDER":
                return parsed[1].strip().lower()
    except (OSError, ImportError, ValueError):
        pass
    return "edge"


def _call_provider():
    """Use the user's selected TTS engine for calls unless explicitly overridden.

    Silently forcing Piper here made call audio differ from the configured
    JARVIS voice and bypassed the provider the user had already validated.
    """
    configured = os.environ.get("JARVIS_CALL_TTS_PROVIDER", "").strip().lower()
    return configured or _provider()


class TTSManager:
    """Edge speaks the whole reply; local engines synthesize ahead of playback."""
    def __init__(self):
        self.queue = queue.Queue(maxsize=64)
        self.running = True
        self.worker_alive = False
        self._gen = 0
        self._proc = None
        self.last_error = ""
        self.last_provider = ""
        self.last_spoken_text = ""
        self.last_started = 0.0
        self.last_finished = 0.0
        self.last_pipeline_metrics = {}
        self._active_lock = threading.Lock()
        self._active_playback = False
        self._call_synth_lock = threading.Lock()
        self._thread = threading.Thread(target=self._queue_worker, daemon=True, name="JarvisTTS")
        self._thread.start()
        # Piper's model is warmed asynchronously at startup, not on the first
        # user-facing response. Native-library failures remain visible in logs.
        if _provider() == "piper":
            threading.Thread(target=self._warm_piper, daemon=True, name="PiperWarmup").start()
        elif _provider() == "say":
            threading.Thread(target=self._warm_say, daemon=True, name="ZipSayWarmup").start()
        elif _provider() == "phonon":
            threading.Thread(target=self._warm_phonon, daemon=True, name="PhononWarmup").start()
        elif _provider() == "kokoro":
            threading.Thread(target=self._warm_kokoro, daemon=True, name="KokoroWarmup").start()
        elif _provider() == "kitten":
            threading.Thread(target=self._warm_kitten, daemon=True, name="KittenWarmup").start()
        if _call_provider() == "piper" and _provider() != "piper":
            threading.Thread(target=self._warm_call_piper, daemon=True, name="CallPiperWarmup").start()

    def _warm_piper(self):
        try:
            from voice.piper_tts import warmup
            warmup()
            print("[TTS] Piper localhost service ready; model preloaded.", flush=True)
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS ERROR] Piper preload failed: {exc}", flush=True)

    def _warm_call_piper(self):
        try:
            # Load the model in this process once; do not start a second server
            # or duplicate the model in RAM just for call audio.
            from voice.piper_tts import _load, _synth_lock
            with _synth_lock:
                _load()
            print("[TTS] Call-only Piper voice preloaded.", flush=True)
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS WARN] Call-only Piper preload failed: {exc}", flush=True)

    def _warm_say(self):
        try:
            from voice.jarvis_voice_runtime import ensure_server
            ensure_server()
            print("[TTS] ZIP say socket ready; Sherpa model loads on first speech.", flush=True)
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS ERROR] ZIP say server startup failed: {exc}", flush=True)

    def _warm_phonon(self):
        try:
            from voice.phonon_tts import warmup
            warmup()
            print("[TTS] Phonon persistent worker ready; model preloaded.", flush=True)
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS WARN] Phonon preload failed; CLI fallback remains available: {exc}", flush=True)

    def _warm_kokoro(self):
        try:
            from voice.kokoro_tts import warmup
            warmup()
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS ERROR] Kokoro preload failed: {exc}", flush=True)

    def _warm_kitten(self):
        try:
            from voice.kitten_tts import warmup
            warmup()
            print("[TTS] KittenTTS Pico worker ready; Otis model preloaded.", flush=True)
        except Exception as exc:
            self.last_error = str(exc)
            print(f"[TTS ERROR] KittenTTS worker startup failed: {exc}", flush=True)

    def _run_provider(self, text, speed=1.0, gen=None, voice=None):
        gen = self._gen if gen is None else gen
        provider = _provider()
        if provider == "say":
            from voice.jarvis_voice_runtime import speak as say_speak
            result = True
            for s in phonon_chunk_text(text):  # first ~50 words, then ~15-word sentence-aligned chunks
                if self._gen != gen:
                    break
                say_speak(s)
        elif provider == "piper":
            from voice.piper_tts import speak as piper_speak
            result = piper_speak(text, wait=True, speed=speed)
        elif provider == "sherpa":
            result = self._play_pipeline(provider, text, speed, gen)
        elif provider == "edge":
            result = edge_speak(text, wait=True)
        elif provider == "phonon":
            # The producer synthesizes ahead while one continuous mpv stream plays.
            result = self._play_pipeline(provider, text, speed, gen)
        elif provider == "kokoro":
            # Reuse the preloaded Kokoro worker and the common buffered playback pipeline.
            result = self._play_pipeline(provider, text, speed, gen, voice=voice)
        elif provider == "kitten":
            # Use KittenTTS's persistent ONNX worker and JARVIS's interruptible player.
            result = self._play_pipeline(provider, text, speed, gen, voice=voice)
        else:
            raise RuntimeError(f"Unknown JARVIS_TTS_PROVIDER {provider!r}; choose say, edge, piper, sherpa, phonon, kokoro, or kitten.")
        if not result:
            raise RuntimeError(f"{provider} TTS playback failed")
        return provider

    def _speak_with_fallbacks(self, text, speed=1.0, gen=None, voice=None):
        try:
            with self._active_lock:
                self._active_playback = True
            try:
                self.last_provider = self._run_provider(text, speed, gen, voice=voice)
                self.last_error = ""
                return True
            except Exception as exc:
                primary_error = str(exc)
                if _provider() in ("say", "kitten", "kokoro") and self._gen == gen:
                    print(
                        f"[TTS WARN] Local voice unavailable; falling back to Edge TTS: "
                        f"{type(exc).__name__}: {primary_error}",
                        flush=True,
                    )
                    # Keep the originating file and line in the log. A short
                    # exception message alone is insufficient to diagnose worker,
                    # phonemizer, WAV, and playback failures.
                    print(traceback.format_exc(), flush=True)
                    if edge_speak(text, wait=True):
                        self.last_provider = "edge-fallback"
                        self.last_error = ""
                        return True
                self.last_provider = ""
                self.last_error = primary_error
                return False
        finally:
            with self._active_lock:
                self._active_playback = False
            self.last_finished = time.monotonic()

    def _queue_worker(self):
        self.worker_alive = True
        try:
            while self.running:
                try:
                    item = self.queue.get(timeout=0.2)
                except queue.Empty:
                    continue
                try:
                    if item is None:
                        break
                    text, speed, gen, voice = item
                    self.last_spoken_text = str(text).strip()
                    self.last_started = time.monotonic()
                    if self._gen == gen:
                        if not self._speak_with_fallbacks(text, speed, gen, voice=voice):
                            if "status -15" not in str(self.last_error) and self._gen == gen:
                                print(f"[TTS ERROR] {self.last_error or 'Speech playback failed.'}", flush=True)
                finally:
                    self.queue.task_done()
        finally:
            self.worker_alive = False

    # ---- local pipeline: synth sentence N+1 while sentence N plays ----
    def _synth(self, provider, sentence, speed, voice=None):
        if provider == "piper":
            from voice.piper_tts import _synthesize_to_wav
            return _synthesize_to_wav(sentence)
        if provider == "phonon":
            from voice.phonon_tts import synth
            return synth(sentence)
        if provider == "kokoro":
            from voice.kokoro_tts import synth
            selected_voice = (voice or _normal_kokoro_voice()).strip()
            return synth(sentence, voice=selected_voice, speed=speed)
        if provider == "kitten":
            from voice.kitten_tts import synth
            base_speed = float(os.environ.get("JARVIS_KITTEN_SPEED", "0.88"))
            effective_speed = max(0.5, min(2.0, base_speed * float(speed)))
            selected_voice = str(voice or os.environ.get("JARVIS_KITTEN_VOICE") or "otis_en").strip() or "otis_en"
            return synth(sentence, speed=effective_speed, voice=selected_voice)
        from voice import sherpa_tts as st
        import soundfile as sf
        voice = os.environ.get("JARVIS_SHERPA_VOICE", "alan").strip().lower()
        voice = voice if voice in ("alan", "bryce") else "alan"
        audio = st._engine(voice).generate(sentence, sid=0, speed=max(0.5, min(2.0, float(speed))))
        if audio.samples is None or len(audio.samples) == 0:
            raise RuntimeError("Sherpa returned no audio samples.")
        out = st._paths(voice)["output"]
        out.mkdir(parents=True, exist_ok=True)
        fd, name = tempfile.mkstemp(prefix="speech-", suffix=".wav", dir=str(out))
        os.close(fd)
        sf.write(name, audio.samples, audio.sample_rate)
        return Path(name)

    def synthesize_for_call(self, text, speed=1.0):
        """Create a WAV for Telecom downlink without playing it on the device speaker.

        The normal TTS queue plays through mpv, which bypasses the phone-call
        downlink. Calls therefore use the configured local WAV synthesizer.
        Edge/say configurations use the installed Sherpa model as the WAV
        synthesis backend; no second playback process is started.
        """
        spoken = to_speakable(text)
        if not spoken:
            raise ValueError("Call speech text is empty.")
        provider = _call_provider()
        if provider in ("edge", "say"):
            provider = "sherpa"
        if provider not in ("piper", "phonon", "sherpa", "kokoro", "kitten"):
            provider = "sherpa"
        fallback = _provider()
        if fallback in ("edge", "say"):
            fallback = "sherpa"
        if fallback == provider and provider != "sherpa":
            fallback = "sherpa"
        print(f"[JARVIS CALL TTS] Selected local provider={provider}.", flush=True)
        try:
            with self._call_synth_lock:
                path = self._synth(provider, spoken, speed)
            path = Path(path)
            if not path.is_file():
                raise RuntimeError(f"{provider} call synthesizer did not create a WAV file.")
            return path
        except Exception as exc:
            # A local call must remain usable if the selected voice worker is
            # unavailable; use the lightweight local Sherpa voice as fallback.
            if fallback != provider:
                print(
                    f"[TTS WARN] Call provider {provider} unavailable; using {fallback}: {exc}",
                    flush=True,
                )
                with self._call_synth_lock:
                    path = self._synth(fallback, spoken, speed)
                path = Path(path)
                if path.is_file():
                    print(f"[JARVIS CALL TTS] Fallback provider={fallback}.", flush=True)
                    return path
            raise

    def _put(self, q, item, gen):
        while self._gen == gen:
            try:
                q.put(item, timeout=0.2)
                return True
            except queue.Full:
                pass
        return False

    def _play_pipeline(self, provider, text, speed, gen, voice=None):
        # The producer synthesizes ahead into a two-item queue while mpv plays
        # one continuous stream. Kokoro receives the complete reply in one
        # worker request. Kitten Pico gets longer, sentence-aware phrases: its
        # short 15-word follow-up chunks reset prosody too frequently.
        if provider == "kokoro":
            sentences = [text]
        elif provider == "kitten":
            from voice.text_chunking import kitten_chunk_text
            sentences = kitten_chunk_text(text)
        else:
            sentences = phonon_chunk_text(text)

        q = queue.Queue(maxsize=2)  # two ready-ahead chunks while one chunk plays
        errors = []
        first_ready = threading.Event()
        pipeline_started = time.monotonic()
        synth_metrics = {"seconds": 0.0, "audio_seconds": 0.0, "chunks": 0}
        synth_metrics_lock = threading.Lock()

        def producer():
            try:
                for sentence in sentences:
                    if self._gen != gen:
                        break
                    synth_started = time.monotonic()
                    path = self._synth(provider, sentence, speed, voice=voice)
                    synth_elapsed = time.monotonic() - synth_started
                    with wave.open(str(path), "rb") as generated_wav:
                        audio_seconds = (
                            generated_wav.getnframes() / generated_wav.getframerate()
                            if generated_wav.getframerate() else 0.0
                        )
                    with synth_metrics_lock:
                        synth_metrics["seconds"] += synth_elapsed
                        synth_metrics["audio_seconds"] += audio_seconds
                        synth_metrics["chunks"] += 1
                    if not self._put(q, path, gen):
                        Path(path).unlink(missing_ok=True)
                        break
                    first_ready.set()
            except Exception as exc:
                errors.append(exc)
            finally:
                first_ready.set()
                self._put(q, None, gen)

        threading.Thread(target=producer, daemon=True, name="TTSSynth").start()
        first_ready.wait()

        proc = None
        audio_format = None
        chunk_count = 0
        starvation_seconds = 0.0
        starvation_events = 0
        first_chunk_seconds = 0.0
        playback_started = None
        interrupted = False

        try:
            while True:
                wait_started = time.monotonic()
                try:
                    path = q.get(timeout=0.2)
                except queue.Empty:
                    waited = time.monotonic() - wait_started
                    if proc is not None and self._gen == gen:
                        starvation_seconds += waited
                        starvation_events += 1
                    if self._gen != gen:
                        interrupted = True
                        break
                    continue

                if path is None:
                    break

                try:
                    if self._gen != gen:
                        interrupted = True
                        break

                    with wave.open(str(path), "rb") as wav:
                        if wav.getcomptype() != "NONE":
                            raise RuntimeError(
                                f"{provider} returned unsupported WAV compression: {wav.getcomptype()}"
                            )
                        params = (
                            wav.getnchannels(),
                            wav.getsampwidth(),
                            wav.getframerate(),
                        )
                        if audio_format is None:
                            channels, sample_width, sample_rate = params
                            audio_format = params
                            proc = subprocess.Popen(
                                _mpv_raw_audio_command(sample_width, sample_rate, channels),
                                stdin=subprocess.PIPE,
                                stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL,
                                bufsize=0,
                            )
                            self._proc = proc
                            first_chunk_seconds = time.monotonic() - pipeline_started
                            playback_started = time.monotonic()
                        elif params != audio_format:
                            raise RuntimeError(
                                f"{provider} WAV format changed between chunks: "
                                f"{audio_format} -> {params}"
                            )

                        while self._gen == gen:
                            frames = wav.readframes(8192)
                            if not frames:
                                break
                            try:
                                remaining = memoryview(frames)
                                while remaining:
                                    written = proc.stdin.write(remaining)
                                    if not written:
                                        raise BrokenPipeError("mpv audio pipe accepted zero bytes")
                                    remaining = remaining[written:]
                            except (BrokenPipeError, OSError):
                                if self._gen == gen:
                                    raise RuntimeError("mpv closed its audio input unexpectedly")
                                interrupted = True
                                break

                    chunk_count += 1
                finally:
                    Path(path).unlink(missing_ok=True)
                    q.task_done()

                if interrupted:
                    break

            if proc is not None and proc.stdin and not proc.stdin.closed:
                try:
                    proc.stdin.close()
                except OSError:
                    pass
            if proc is not None and not interrupted and self._gen == gen:
                return_code = proc.wait()
                if return_code:
                    raise RuntimeError(f"mpv exited with status {return_code}")
            elif proc is not None and proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=1.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
        finally:
            if proc is not None:
                if proc.stdin and not proc.stdin.closed:
                    try:
                        proc.stdin.close()
                    except OSError:
                        pass
                if proc.poll() is None:
                    proc.terminate()
                    try:
                        proc.wait(timeout=1.0)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        proc.wait()
                if self._proc is proc:
                    self._proc = None

        self.last_pipeline_metrics = {
            "chunks": chunk_count,
            "synthesized_chunks": synth_metrics["chunks"],
            "synthesis_seconds": round(synth_metrics["seconds"], 3),
            "generated_audio_seconds": round(synth_metrics["audio_seconds"], 3),
            # Standard RTF = wall-clock synthesis time / generated audio duration.
            "synthesis_rtf": round(
                synth_metrics["seconds"] / synth_metrics["audio_seconds"], 3
            ) if synth_metrics["audio_seconds"] > 0 else 0.0,
            "rtf_target": float(os.environ.get("JARVIS_KOKORO_RTF_TARGET", "0.2")),
            "rtf_within_target": (
                synth_metrics["seconds"] / synth_metrics["audio_seconds"]
                <= float(os.environ.get("JARVIS_KOKORO_RTF_TARGET", "0.2"))
            ) if synth_metrics["audio_seconds"] > 0 else False,
            "first_chunk_seconds": round(first_chunk_seconds, 3),
            "queue_starvation_seconds": round(starvation_seconds, 3),
            "queue_starvation_events": starvation_events,
            "playback_seconds": round(time.monotonic() - playback_started, 3)
                if playback_started is not None else 0.0,
        }
        if interrupted or self._gen != gen:
            return True
        if errors:
            raise errors[0]
        return True

    def speak(self, text, speed=1.0, user_prompt="", voice=None):
        if text is None:
            return False
        text = to_speakable(text)
        if not text or not self.running:
            return False
        self.interrupt()
        if _provider() == "kokoro" and voice is None:
            from voice.voice_policy import choose_kokoro_voice
            voice = choose_kokoro_voice(user_prompt, text)
        try:
            # Edge gets the whole reply; local engines split into sentences inside _play_pipeline.
            self.queue.put_nowait((text, speed, self._gen, voice))
            return True
        except queue.Full:
            self.clear()
            self.last_error = "TTS client queue full"
            return False

    def speak_blocking(self, text, speed=1.0):
        text = to_speakable(text) if text is not None else ""
        if not text:
            return False
        self.last_spoken_text = text
        self.last_started = time.monotonic()
        voice = _normal_kokoro_voice() if _provider() == "kokoro" else None
        return self._speak_with_fallbacks(text, speed, self._gen, voice=voice)

    def interrupt(self):
        self._gen += 1
        proc = self._proc
        if proc is not None and proc.poll() is None:
            try:
                proc.terminate()
            except OSError:
                pass
        self.clear()
        try:
            edge_interrupt()
        except Exception:
            pass
        try:
            from voice.piper_tts import interrupt as piper_interrupt
            piper_interrupt()
        except Exception:
            pass
        try:
            from voice.sherpa_tts import interrupt as sherpa_interrupt
            sherpa_interrupt()
        except Exception:
            pass
        try:
            from voice.phonon_tts import interrupt as phonon_interrupt
            phonon_interrupt()
        except Exception:
            pass
        try:
            from voice.kokoro_tts import interrupt as kokoro_interrupt
            kokoro_interrupt()
        except Exception:
            pass
        try:
            from voice.jarvis_voice_runtime import interrupt as say_interrupt
            say_interrupt()
        except Exception:
            pass

    def clear(self):
        try:
            while True:
                self.queue.get_nowait()
                self.queue.task_done()
        except queue.Empty:
            pass

    def stop(self):
        self.running = False
        self.clear()
        try:
            self.queue.put_nowait(None)
        except queue.Full:
            pass
        if self._thread.is_alive():
            self._thread.join(timeout=1.0)

    def status(self):
        with self._active_lock:
            active = self._active_playback
        provider = _provider()
        if provider == "say":
            voice = os.environ.get("JARVIS_SHERPA_VOICE", "alan").strip().lower()
            primary = f"say/{voice if voice in ('alan', 'bryce') else 'alan'} (ZIP socket server)"
            model = str(Path.home() / "jarvis_voice")
        elif provider == "piper":
            from voice.piper_tts import _settings
            model = str(_settings()["model"])
            primary = f"piper/{Path(model).name}"
        elif provider == "sherpa":
            voice = os.environ.get("JARVIS_SHERPA_VOICE", "alan").strip().lower()
            if voice not in ("alan", "bryce"):
                voice = "alan"
            model_name = "en_GB-alan-medium.onnx" if voice == "alan" else "en_US-bryce-medium.onnx"
            model = str(Path(__file__).resolve().parents[1] / "models" / "sherpa" / voice / model_name)
            primary = f"sherpa/{voice}/{model_name}"
        elif provider == "phonon":
            model = "phonon/" + (os.environ.get("JARVIS_PHONON_VOICE", "").strip() or "default")
            primary = model
        elif provider == "kokoro":
            voice = _normal_kokoro_voice()
            try:
                from voice.kokoro_tts import model_for_voice
                model = str(model_for_voice(voice))
            except Exception:
                model = str(Path(__file__).resolve().parents[1] / "models/kokoro82m/kokoro-v1.0.fp16.onnx")
            primary = f"kokoro82m/{voice} (normal + matching whisper)"
        elif provider == "kitten":
            default_cache = Path(__file__).resolve().parents[1] / "cache" / "huggingface"
            model = str(Path(os.environ.get("JARVIS_KITTEN_CACHE", str(default_cache))).expanduser())
            selected_voice = os.environ.get("JARVIS_KITTEN_VOICE", "otis_en").strip().lower()
            primary = f"kitten-tts-2-pico/{selected_voice} (bundled JARVIS ONNX worker)"
        else:
            model = "edge-tts/en-GB-RyanNeural"
            primary = model
        return {
            "worker_alive": self.worker_alive,
            "active_playback": active,
            "primary_provider": primary,
            "last_provider": self.last_provider,
            "last_spoken_text": self.last_spoken_text,
            "last_error": self.last_error,
            "last_started": self.last_started,
            "last_finished": self.last_finished,
            "queue_pending": self.queue.qsize(),
            "pipeline_metrics": dict(self.last_pipeline_metrics),
            "fish_available": False,
            "sherpa_available": provider in ("sherpa", "say"),
            "kokoro_available": provider == "kokoro",
            "kitten_available": provider == "kitten",
            "android_tts_available": False,
            "socket": None,
            "model": model,
        }


tts = TTSManager()
