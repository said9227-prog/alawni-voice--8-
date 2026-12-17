# ALAWNI VOICE – العوني الصوتي

Native Android offline English voice assistant powered exclusively by **NVIDIA Parakeet TDT-CTC 110M INT8** through **Sherpa-ONNX 1.13.8**. Moonshine is not an application dependency or recognition engine.

## Parakeet English model installation

The 136.5 MB Parakeet model is **not bundled in the APK**. The app downloads it after installation or imports the files from local storage.

### Option A: In-app download (recommended)
1. Open **ALAWNI VOICE** → **AI MODEL MANAGER**.
2. Confirm download of **Parakeet TDT-CTC 110M INT8 (English)**.
3. The app downloads four files with retry and HTTP Range resume support:
   - `encoder.int8.onnx` — 131,113,202 bytes
   - `decoder.int8.onnx` — 3,955,863 bytes
   - `joiner.int8.onnx` — 1,411,403 bytes
   - `tokens.txt` — 9,953 bytes
4. Each file is checked against its expected size and SHA-256 digest before installation.
5. The model is copied to private app storage at `filesDir/models/parakeet-tdt-ctc-110m-en-int8` and mirrored under:
   `Download/ALAWNI VOICE/Models/parakeet-tdt-ctc-110m-en-int8/`

The private copy is retained across normal app updates. The APK itself does not contain model weights.

### Option B: Offline import
1. Download all four files listed above from the Parakeet package repository.
2. Open **AI MODEL MANAGER** → **Import Files** or **From Folder**.
3. Select all four files. The app verifies their sizes and SHA-256 digests before accepting the package.

No broad storage permission is required for import; Android's Storage Access Framework grants access to the selected files.

## Recognition behavior
- English-only recognition.
- The app records mono 16 kHz audio and runs offline decoding after recording stops.
- Sherpa-ONNX uses the CPU provider and a configurable limit of one or two threads.
- The recognizer is unloaded automatically after the configured idle period to reduce memory use.
- This model does not provide Arabic recognition.
- Command aliases are matched after transcription. The saved vocabulary screen does not claim to alter Parakeet decoding.

## Model and runtime attribution
- Model base: `nvidia/parakeet-tdt_ctc-110m`.
- ONNX INT8 transducer package: `krut42/voice-parakeet-tdt-110m-en-int8`.
- Model license: **CC BY 4.0**.
- Runtime: **k2-fsa/sherpa-onnx 1.13.8**.

## GitHub Actions
The Parakeet migration branch is intentionally excluded from automatic push builds while implementation and source validation are in progress. Run the APK workflow manually only after the project checks are complete.
