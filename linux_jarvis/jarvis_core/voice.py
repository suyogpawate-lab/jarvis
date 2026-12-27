import shutil, subprocess, tempfile
from pathlib import Path

def transcribe_whistle(wav_path:str,language:str="en")->dict:
    """Local Cactus Whistle transcription from supported 16 kHz mono WAV."""
    if language not in {"en","de","fr","es","it","nl","pl"}: raise ValueError("Whistle supports en/de/fr/es/it/nl/pl")
    import cactus
    return cactus.transcribe(wav_path,language=language)

class SileroVad:
    """Silero VAD ONNX wrapper. Caller supplies 16 kHz mono float chunks."""
    def __init__(self):
        from silero_vad import load_silero_vad
        self.model=load_silero_vad(onnx=True)
    def probability(self,samples):
        import torch
        chunk=torch.as_tensor(samples,dtype=torch.float32).flatten()
        if chunk.numel() not in (512,1024,1536): raise ValueError("Expected 512/1024/1536 samples at 16 kHz")
        result=self.model(chunk,16000)
        return float(result.item() if hasattr(result,"item") else result)

def speak_phonon(text:str,output:str|None=None)->Path:
    binary=shutil.which("ptts")
    if not binary: raise RuntimeError("Install Phonon runtime: python -m pip install ptts")
    target=Path(output) if output else Path(tempfile.mkstemp(prefix="jarvis-",suffix=".wav")[1])
    subprocess.run([binary,"--model","hf://gradium/phonon-6.8m-en","--lang","en",text,"-o",str(target)],check=True,timeout=180)
    return target
