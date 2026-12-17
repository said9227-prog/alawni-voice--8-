# ALAWNI VOICE — العوني الصوتي

ALAWNI VOICE is an Android voice-command assistant built around **NVIDIA Parakeet TDT-CTC 110M INT8 (English)** and **Sherpa-ONNX 1.13.8**.

## Recognition engine

- Parakeet TDT-CTC 110M INT8 is the only speech-recognition model in this project.
- Moonshine is not used and is not included as an application dependency.
- Recognition is English-only. This model does not recognize Arabic.
- Audio is captured as mono 16 kHz PCM and decoded offline after recording stops. Partial/live streaming transcription is not claimed.
- CPU inference is limited to one or two threads. The recognizer is unloaded after an idle timeout to reduce memory and battery use.
- The model is downloaded after installation (or imported by the user); its approximately 136.5 MB weights are not bundled in the APK.

## Model installation

Open **AI MODEL MANAGER** in the app and download the Parakeet English package, or import the four files from local storage:

- `encoder.int8.onnx`
- `decoder.int8.onnx`
- `joiner.int8.onnx`
- `tokens.txt`

Each file is checked against its pinned size and SHA-256 digest. The app keeps a private copy under its files directory so normal APK updates do not remove the model. It also mirrors the package to the user-visible Downloads location when Android storage APIs permit it.

See [MODEL_INSTALLATION.md](MODEL_INSTALLATION.md) for installation, storage, and recognition details.

## Voice commands

The app provides an in-app microphone and a floating voice button. After transcription, the command parser resolves configured aliases and supported English command patterns, then the Android action layer executes allowed actions. Saved vocabulary entries are local command hints/aliases; they do not modify Parakeet's acoustic model or decoding.

## Build policy

The Parakeet migration branch is excluded from automatic push builds while source changes and review are in progress. The APK workflow is started manually only after the implementation and source checks are complete.

The GitHub Actions workflow downloads and verifies the Sherpa-ONNX Android AAR, runs unit tests, builds the debug APK, verifies its Android signature, and uploads the APK and diagnostic logs.

## Repository layout

- `app/src/main/java/com/example/speech/ParakeetEngine.kt` — Sherpa-ONNX offline recognizer.
- `app/src/main/java/com/example/speech/ModelDownloadManager.kt` — pinned model download and integrity checks.
- `app/src/main/java/com/example/speech/ModelStorageManager.kt` — import, private storage, and Downloads mirroring.
- `app/src/main/java/com/example/service/VoiceSessionCoordinator.kt` — recording, transcription, and command execution flow.
- `.github/workflows/build-apk.yml` — manual APK build workflow.
