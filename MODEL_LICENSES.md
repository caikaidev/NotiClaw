# Model Licenses

NotiClaw does not bundle any `.litertlm` LLM weights inside the APK. Users may
import a local `.litertlm` file and remain responsible for that model's terms.

Official on-device English TTS voice packs supported for download/import (and
future Play Asset Delivery `install-time` asset packs) have been individually
reviewed for commercial use and redistribution:

## 1. KittenTTS Nano EN v0.8 INT8 (Default Lightweight Tier)

| Field | Reviewed value |
|---|---|
| Model name and version | `kitten-nano-en-v0_8-int8` (`KittenML/kitten-tts-nano-0.8-int8`, packaged for sherpa-onnx) |
| Source URL | `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_8-int8.tar.bz2` (upstream: `https://huggingface.co/KittenML/kitten-tts-nano-0.8-int8`) |
| License | Apache License 2.0 (model weights + `voices.bin` 8 speakers: `expr-voice-2-m/f` .. `expr-voice-5-m/f`) |
| Commercial use allowed | Yes (Apache-2.0) |
| Redistribution allowed | Yes (Apache-2.0; retain `LICENSE` notice) |
| Modification allowed | Yes (Apache-2.0) |
| Attribution requirements | Retain Apache-2.0 license text and KittenML / k2-fsa notices |
| SHA-256 | `6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd` |

## 2. Kokoro-82M EN v0.19 INT8 (Optional Flagship Tier)

| Field | Reviewed value |
|---|---|
| Model name and version | `kokoro-int8-en-v0_19` (`hexgrad/Kokoro-82M` INT8 quantized for sherpa-onnx) |
| Source URL | `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2` (upstream: `https://huggingface.co/hexgrad/Kokoro-82M`) |
| License | Apache License 2.0 (model weights + `voices.bin` 11 speakers: `af`, `af_bella`, `af_nicole`, `af_sarah`, `af_sky`, `am_adam`, `am_michael`, `bf_emma`, `bf_isabella`, `bm_george`, `bm_lewis`) |
| Commercial use allowed | Yes (Apache-2.0) |
| Redistribution allowed | Yes (Apache-2.0; retain license notice) |
| Modification allowed | Yes (Apache-2.0) |
| Attribution requirements | Retain Apache-2.0 license text and hexgrad / k2-fsa notices |
| SHA-256 | `c9f0dd393615805b0bab050c340834d5e684e732aec91c0e860cd30e982c08bd` |

## 3. Shared US English Pronunciation Lexicon

| Field | Reviewed value |
|---|---|
| Model name and version | `lexicon-en-us.txt` (k2-fsa/sherpa-onnx `tts-models`, derived from `hexgrad/misaki`) |
| Source URL | `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/lexicon-en-us.txt` |
| License | Apache License 2.0 |
| Commercial use allowed | Yes (Apache-2.0) |
| Redistribution allowed | Yes (Apache-2.0; retain notice) |
| Modification allowed | Yes (Apache-2.0) |
| Attribution requirements | Retain Apache-2.0 license text and Misaki / k2-fsa notices |
| SHA-256 | `8b67ae549a465eee78f92ecb74644ad90c3c58ce65f19c68baf85878a10ef73a` |

> Note: Non-commercial or license-ambiguous community Piper voices (such as
> `en_US-lessac`, `en_US-ryan`, `en_US-hfc_female`, and `en_US-amy`) are
> explicitly excluded from NotiClaw. Do not bundle or label any additional model
> official until every field above is completed and reviewed separately from the
> application's GPLv3 license.
