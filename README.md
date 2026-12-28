# NOVA — Offline AI for Android and Windows Desktop

NOVA runs language models directly on your Android phone and can also run on a Windows PC through NOVA Desktop. Once a model is downloaded, chatting works offline. No account, cloud inference provider, or API key is required; chats and models stay on your device.

**Repository:** https://github.com/rautshivamxyz-beep/NOVA

## Start here (no coding required)

### 1. Get the app

1. Open [NOVA Releases](https://github.com/rautshivamxyz-beep/NOVA/releases).
2. Open the latest release and download the file named `NOVA-v<version>.apk`.
3. Open the downloaded APK on your Android phone. If Android asks, allow installation from your browser or file manager.
4. If the release page has no APK, check the [GitHub Actions builds](https://github.com/rautshivamxyz-beep/NOVA/actions/workflows/nova-apk.yml). Open a successful run and look for the `NOVA-APK` artifact. Artifacts may not be available for every run.

### 2. Download a model

1. Open NOVA and go to **Models**.
2. Choose a model marked as fitting your device. The app uses **✓** for comfortable, **△** for tight, and **✗** for too large.
3. Download the model and wait for it to finish.
4. Select **Load**, return to chat, and send a message.

Model files are large (often around 1 GB or more). Use Wi-Fi and make sure you have enough free storage. A download can be resumed if interrupted.

### 3. Choose a model that fits

Use the in-app RAM recommendation first; these rough guidelines are only a starting point.

| Phone RAM | Start with | Notes |
|---|---|---|
| 2–3 GB | A 1B-class GGUF | Best chance of fitting; keep other apps closed |
| 4 GB | A small 1B–2B GGUF | 3B models may be too tight once Android is running |
| 6–8 GB | A 2B–3B GGUF | Some 7B models may still be too large |
| 12 GB or more | Try 3B–7B first | Larger models use substantially more memory |

A smaller quantized model (for example, Q4 or Q3) usually needs less memory. Bigger models are not automatically better on a phone: if a model does not fit, NOVA may become slow or Android may close it.

## Hybrid memory on Android (experimental)

NOVA's Android llama.cpp engine has an optional **Hybrid mmap** profile for memory-constrained phones.

- llama.cpp maps the GGUF model file from its existing storage location and enables its lazy tensor-row loading mode where the model architecture supports it.
- Android/Linux controls the mapped file's page cache: recently used pages may stay in RAM, while clean pages can be reclaimed under memory pressure. NOVA does not invent a layer-importance ranking or copy the weights into a second cache file.
- Every transformer layer is still required for normal inference. A page that is evicted may need to be read from storage again, which can make generation slow.
- KV cache remains in RAM. NOVA's existing quantized K-cache and Flash Attention settings help reduce its footprint; this change does not provide disk-backed KV cache.
- NOVA chooses a smaller context and batch on low-RAM devices. On a 4 GB phone the initial profile is normally 1,024 context tokens / 64 batch tokens, or 512 / 32 when very little RAM is free. The profile is recalculated before each model load.
- Model mmap is not a guarantee that every model will load. A large 4B model may still cause storage page-ins, slow generation, or Android process termination. Start with a smaller model and compare sustained tokens/second before trying a larger quant.

The setting is under **Settings → Model Memory → Hybrid mmap for model weights**. Changes take effect on the next model load. Keep this enabled on low-memory phones unless you are testing standard loading.

Developers rebuilding the native binding should run **Actions → Update llama.cpp engine** on their feature branch. The workflow applies `tmp/patch_engine_hybrid.py` after the existing NOVA engine patches and commits the rebuilt AAR back to that branch.

## Build an APK on GitHub (recommended)

You do **not** need Termux or Android Studio to use GitHub Actions.

1. Open the [NOVA Actions workflow](https://github.com/rautshivamxyz-beep/NOVA/actions/workflows/nova-apk.yml).
2. Select **Run workflow** if that option is available, or push a commit to `main`.
3. Open the workflow run and wait for it to finish.
4. Download the APK from the release created by the workflow, or use the `NOVA-APK` artifact if one is available.

A successful build does not automatically install the app on your phone.

### Build locally (developers)

Requirements: JDK 17 and Android SDK 35. Open the `android/` directory in Android Studio, or run:

```bash
cd android
./gradlew assembleDebug
```

The debug APK should be at `android/app/build/outputs/apk/debug/app-debug.apk` relative to the repository root. Local builds need a working Android SDK setup.

## NOVA Desktop for Windows

NOVA Desktop is a standalone Windows application that opens in its own **NOVA.exe** window. It uses a local llama.cpp engine; it does not use BlueStacks or open a browser tab.

### Download and start

The [Windows build workflow](https://github.com/rautshivamxyz-beep/NOVA/actions/workflows/nova-desktop-windows.yml) publishes two artifacts after a successful run:

- **NOVA-Windows-Installer** — the standard per-user Windows installer.
- **NOVA-Native-Windows** — a portable ZIP containing the desktop application.

For the installer, download and run `NOVA-Setup.exe`. For the portable version, extract the ZIP to a writable folder and start `NOVA.exe`.

### Add your local model

1. Place a compatible `.gguf` model in `%LOCALAPPDATA%\NOVA\models\`.
2. Launch NOVA and select the model to load.
3. Start chatting. After the app and model are on the PC, local inference works without an internet connection.

The Microsoft WebView2 Runtime is required for the embedded app window. It is already present on most current Windows 10/11 systems; install it once only if Windows reports that it is missing.

The Windows build includes an NVIDIA CUDA backend for supported GPUs, with CPU fallback. See [desktop/README.md](desktop/README.md) for the complete installation, privacy, model-path, and GPU notes.
 
## Common problems

- **The app says no model is loaded:** Open **Models**, download a compatible model, and tap **Load**.
- **Download is slow or interrupted:** Use Wi-Fi, check free storage, and retry the download.
- **Model fails to load or the app closes:** Choose a smaller model, close other apps, and retry.
- **The model is marked too large:** Do not force it on a low-memory phone; try a smaller model or quantization.
- **No APK artifact appears:** Artifacts may be skipped or unavailable. Check the [Releases page](https://github.com/rautshivamxyz-beep/NOVA/releases).
- **GitHub build fails:** Open the failed run, select the failed job, and inspect the first actual error in the logs. Share that error when asking for help.

When reporting a problem, include your phone model, Android version, model filename/quantization, and the relevant build or app error. Do not post passwords, access tokens, or private keys.

## What NOVA contains

The native Android app lives in `android/`. Main source files are under `android/app/src/main/java/org/nova/`:

- `MainActivity.kt` — chat interface and response controls
- `ModelsActivity.kt` — model download, import, load, and delete
- `NovaEngine.kt` — inference engine lifecycle
- `ModelCatalog.kt` — model catalog and storage paths
- `ModelDownloader.kt` — downloads and local model import
- `DeviceCapabilities.kt` — device RAM checks
- `Settings.kt` — saved chat settings

The app uses the Android llama.cpp binding at `android/app/libs/llama-release.aar`.

## Useful links

- [Download NOVA (Releases)](https://github.com/rautshivamxyz-beep/NOVA/releases)
- [Build workflow](https://github.com/rautshivamxyz-beep/NOVA/actions/workflows/nova-apk.yml)
- [All workflow runs](https://github.com/rautshivamxyz-beep/NOVA/actions)
- [Browse Android source code](https://github.com/rautshivamxyz-beep/NOVA/tree/main/android)
- [Report a bug or request a feature](https://github.com/rautshivamxyz-beep/NOVA/issues/new/choose)

## Developer notes

- `android/` contains the maintained native Android application.
- `desktop/` contains the Windows desktop host and its local interface. Read `desktop/README.md` before changing desktop packaging or launcher behavior.
- `.github/workflows/` contains build and test automation. Check workflow references before removing scripts or data used by CI.
- `tmp/` contains versioned patch scripts used by repository automation. Do not treat it as disposable build output.
- `.editorconfig` is the formatting baseline for the project.
- Old Kivy prototypes, backup snapshots, decompilation dumps, and device logs are not part of the active source tree.
- NOVA runs one local model at a time.
- Model quality, speed, licensing, and memory use depend on the selected GGUF model and device.
- The project uses llama.cpp and its Android binding. Check the relevant upstream and model licenses before redistributing builds or models.
- See [CODEBASE.md](CODEBASE.md) for a map of the source files and project boundaries.
