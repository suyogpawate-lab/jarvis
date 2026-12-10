# Third-party notices

## OpenWakeWord Android implementation

The Kotlin Android implementation in `app/src/main/java/com/openwakeword/OpenWakeWord.kt` is adapted from
[msnilsen/openwakeword-android](https://github.com/msnilsen/openwakeword-android), pinned to commit
`b49f3ab14cf558ac0c2aef73a5e6c83da7a08558`. The implementation is licensed under Apache License 2.0.

## OpenWakeWord pretrained model assets

The `hey_jarvis_v0.1.onnx` wake-word classifier is a pretrained OpenWakeWord model from
[dscripka/openWakeWord](https://github.com/dscripka/openWakeWord). The pretrained wake-word models are
licensed under Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International (CC BY-NC-SA 4.0).
The shared `melspectrogram.onnx` and `embedding_model.onnx` preprocessing assets are distributed under
their respective upstream licenses; the Google speech-embedding implementation is Apache-2.0.

The three ONNX assets are fetched at build time from the pinned Android port commit and are not checked
into this repository. This keeps the source repository small while making the build reproducible.
