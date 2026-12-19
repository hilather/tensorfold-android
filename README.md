<p align="center">
  <img src="docs/brand/tritspeed-icon.svg" alt="tritspeed icon" height="104">
</p>

<h1 align="center">tritspeed for Android</h1>

<p align="center">
  A modified fork of LocalFrontier (ThinkOffApp/tensorfold-android) that uses the TensorFold engine. See <a href="NOTICE">NOTICE</a>.
</p>

<p align="center">
  <strong>Offline voice and text chat for Android running Qwen4-35B-A3B (NVFP4) completely on device</strong>
</p>

<p align="center">
  <a href="#measured-numbers">Measured Numbers</a> ·
  <a href="#build-from-source">Build from Source</a> ·
  <a href="#getting-the-model-onto-the-phone">Model</a> ·
  <a href="#licences">Licences</a>
</p>

<p align="center">
  <strong>Three licences:</strong> the app in this repository (UI, voice, build scripts) is <a href="LICENSE">AGPL-3.0</a>.<br>
  The <a href="https://github.com/ThinkOffApp/TensorFold/tree/android-0.4.0">TensorFold engine</a> that runs the model is Apache 2.0 and lives in its own repository; its NPU kernels are MIT. <a href="#licences">Details</a>
</p>

<p align="center">
  Looking for the iPhone app? See <a href="https://github.com/ThinkOffApp/tensorfold-iphone">ThinkOffApp/tensorfold-iphone</a>.
</p>

---

> [!NOTE]
> **Preview release.** Measured on a **Samsung Galaxy Z Fold8** and a **Samsung Galaxy S26 Ultra** only; no other phone
> has been tried yet. The app runs the model on the phone's GPU through Vulkan (no CPU path). The numbers below
> use the engine's speed settings (4-bit dense weights and two tokens per pass); see [Measured Numbers](#measured-numbers).
> Version 0.4.0 adds **Fast mode**, which reads the prompt on the phone's NPU (Snapdragon Hexagon) instead of the GPU.
> Version 0.4.1 adds a **GPU self-check**: before the first reply it asks the model one question with a known answer,
> and if the phone's GPU gets it wrong the app says so instead of showing garbage. If replies look wrong, open
> **Settings > Copy diagnostics** and paste the result into a GitHub issue: it lists the app version, phone, Android
> version, chip, GPU driver build and the self-check's answer, and no chat text.

<p align="center">
  <img src="docs/img/android-0.4.0.png" alt="TensorFold for Android 0.4.0 on a Galaxy Z Fold8: the model wrote a fireworks animation, shown live next to its code. Fast mode, best runs: Fold8 22.5 tok/s prompt reading and 15.1 tok/s writing; S26 Ultra 19.6 and 13.6 tok/s. Exact mode: Fold8 8.9 and 10.5, S26 Ultra 9.4 and 11.3 tok/s." width="100%">
</p>

**Download:** [LocalFrontier-0.4.1.apk](https://github.com/ThinkOffApp/tensorfold-android/releases/tag/v0.4.1) (release v0.4.1; same engine as 0.4.0).

### Quick Start

1. **Check the phone:** 12 GB of RAM or more, about 49 GB of free storage, Vulkan 1.2 (tested on a Galaxy Z Fold8 and a
   Galaxy S26 Ultra).
2. **Install the APK** from the release. It shows up on the phone as **LocalFrontier** (powered by TensorFold).
3. **Tap Download Model** in the app (about 47 GB, Wi-Fi only by default; it resumes after a pause).
4. **Optional:** turn on **Fast mode** in Settings. On Snapdragon phones with the newest Hexagon NPU (v81) it reads
   prompts on the NPU; elsewhere it reads them on the GPU.

## Demo Video

A Galaxy S26 Ultra, recorded on 9 Dec 2026: a short spoken chat, then in Canvas mode the model writes a small HTML page
(touch to spray glowing particles) and the app runs it beside the chat. It has sound (1 min 59 s).

<p align="center">
  <img src="docs/img/demo-still.jpg" alt="The app on a Galaxy S26 Ultra: Qwen4-35B-A3B wrote a particle animation page, shown live on the right next to its code; 669 tokens at 7.26 tok/s decode in the status line" width="300">
</p>

- [The video as a file](docs/video/demo.mp4) (4 MB)

---

## TensorFold Connect: use the model from other apps and devices

LocalFrontier shares its on-device model through an OpenAI-compatible API, so other software can use a
35-billion-parameter model without the cloud:

- **Connect:** other apps on the same phone ask once, the user taps Allow, and they get their own key for
  `http://127.0.0.1:8765/v1`.
- **Server mode:** tick Settings > Server mode, and a laptop or tablet on the same Wi-Fi can use the phone as a
  private model server with one key.

Any OpenAI client works by changing the base URL. The full API, the steps for Android apps and an example client are
on the **[TensorFold Connect page](connect/README.md)**.

## How It Works

No server and no cloud calls: the 35B language model, speech recognition and spoken replies all run on the phone.

- **Flash-streamed 35B engine:** the model is about 47 GB, far more than the phone's memory. The always-loaded weights
  stay in memory; of the mixture-of-experts layers only the experts the model picks for each token are read from the
  phone's storage, with a bounded cache of recently used experts. The engine runs on the GPU through Vulkan compute
  shaders; a phone without Vulkan 1.2 cannot run it.
- **Two tokens per pass:** a small draft head (made from the model by a script, see below) guesses the next token, and
  one GPU pass checks both. When the guess is right, that pass gives two tokens.
- **Exact mode and Fast mode (Settings):** Exact mode (the default) uses 4-bit cached experts and runs everything on the
  GPU. Fast mode uses 2-bit cached experts, so more of them fit in memory, and on Snapdragon phones reads prompts of 64
  tokens or more on the NPU (Hexagon HMX matrix unit) through `libhmx_prefill_skel.so`. Fast mode is faster and less
  exact. On phones without that NPU, or without the library, the prompt is read on the GPU. On 12 GB phones Fast mode
  caps the expert cache at 3584 MB to leave room for the NPU's copy of the weights.
- **On-device voice (`SpeechLoop`, `SpeechText`):** Android's own on-device speech recogniser and text-to-speech, with
  no network fallback. Listening is off while the model writes and speaks, so it does not hear its own reply.
- **Chat UI (`ChatActivity`):** streaming text, Stop, New chat, conversation settings.
- **Live Canvas (`ChatActivity`):** turn on **Canvas** and the HTML page the model writes runs in a view beside the
  chat, as in the picture above (JavaScript on, no file access).
- **Code formatting (`RichText`):** code blocks in replies get syntax colours (HTML, CSS, JavaScript and other C-like
  code) in a monospace panel; inline code and bold show as formatting.
- **On-device tools (`AgentTools`):** the model can set a timer or an alarm, add a calendar event, write a text
  message, and save or search notes. Each action opens in the phone's own app for you to confirm; notes stay on the
  phone.

---

## Measured Numbers

### 0.4.0 Fast mode on both phones (10 December 2026)

Engine branch `android-0.4.0`, commit `e0150fd55`, with the app's automatic expert cache (3584 MB on these 12 GB
phones in Fast mode). Each run is a fresh process; Power Saving off. Two runs per prompt, both shown, measured the same
evening on the release engine.

| Prompt | Fold8: writing | S26 Ultra: writing |
| --- | ---: | ---: |
| Story (lighthouse) | 13.69, **15.12 tok/s** | **13.58**, 10.51 tok/s |
| Short fact (Finland) | 8.70, **11.83 tok/s** | **11.32**, 7.76 tok/s |
| List (Norway, 10 items) | 11.57, **13.44 tok/s** | **10.35**, 9.07 tok/s |
| Arithmetic (train) | 13.77, **13.79 tok/s** | 9.02, **10.33 tok/s** |

| Long prompt (551 tokens in) | Reading the prompt | Writing |
| --- | ---: | ---: |
| Fold8 | 18.06, **17.25 tok/s** | 9.14 tok/s (the first run stopped with an error after reading; not repeated) |
| S26 Ultra, 6 runs | 16.00 to **17.62 tok/s**, mean 16.5 | 8.12 to **11.08 tok/s**, mean 9.4 |
| S26 Ultra, best run of the evening | **19.64 tok/s** | 10.36 tok/s (same engine, expert cache set to 3072 MB) |
| Fold8, best run of the day | **22.50 tok/s** | 8.38 tok/s (afternoon, the commit before the release, expert cache 3072 MB; the next run read 17.60) |

Prompts of 64 tokens or more are read on the NPU. The app sends its tool instructions (about 146 tokens) with every
chat, so in the app the NPU reads practically every prompt. The first run after the phone has been idle reads fastest;
later runs settle about 20% lower, on the old and new libraries alike (cause not measured).

**Exact mode** (the default) on the same phones: best writing 10.54 tok/s on the Fold8 and 11.26 tok/s on the S26
Ultra; long-prompt reading 8.9 and 9.4 tok/s. Fast mode reads long prompts about 2x faster.

On the Fold8 the NPU path matched the GPU on 64 of 64 teacher-forced tokens (KL 0.0022). Both native libraries are
linked for 16 KB memory pages.

### 0.4.0 Exact mode on both phones (10 December 2026)

Exact mode is the default: 4-bit cached experts, everything on the GPU, expert cache 4608 MB. One fresh process per
prompt, phone at thermal status 0 before each run, Power Saving off. Measured on the engine commits just before the release, whose Exact path is the
same as in 0.4.0.

| Prompt | Fold8: reading | Fold8: writing | S26 Ultra: reading | S26 Ultra: writing |
| --- | ---: | ---: | ---: | ---: |
| Story (lighthouse) | 8.02 tok/s | **9.02 tok/s** | 7.51 tok/s | **11.26 tok/s** |
| Short fact (Finland) | 10.20 tok/s | **10.30 tok/s** | 5.06 tok/s | **6.68 tok/s** |
| Finnish (sauna) | 10.09 tok/s | **8.73 tok/s** | 8.21 tok/s | **10.21 tok/s** |
| List (Norway, 10 items) | 7.77 tok/s | **10.54 tok/s** | 5.57 tok/s | **8.69 tok/s** |
| Arithmetic (train) | 8.84 tok/s | **10.37 tok/s** | 6.95 tok/s | **7.60 tok/s** |
| Code (palindrome) | 9.60 tok/s | **7.75 tok/s** | 5.94 tok/s | **9.70 tok/s** |
| Long prompt (551 tokens in) | 8.87 tok/s (mean of 2) | 5.32 tok/s (mean of 2) | 9.36 tok/s | 7.80 tok/s |

Both phones: 12 GB RAM, Adreno 840, Vulkan 1.4.295 (Fold8 SM-F976B, S26 Ultra SM-S948B). Short prompts are read at
5 to 12 tok/s on both modes; Fast mode's NPU takes prompts of 64 tokens or more.

**Quality of the 4-bit weights.** 192 teacher-forced tokens on the phone's GPU, compared with an 8-bit CPU reference:

| Dense weights | Same top token as the reference |
| --- | ---: |
| 8-bit (`TF_VK_Q4=0`) | 188/192 (97.9%) |
| 4-bit body, 8-bit lm_head (`TF_VK_Q4_LM=0`) | 167/192 (87.0%) |
| 4-bit body and lm_head (default, used in the tables) | 165/192 (85.9%) |

The 4-bit weights are a speed setting: answers can differ from the 8-bit path. Set `TF_VK_Q4=0` for 8-bit.

---

## Repository Structure

| Path | Role |
| --- | --- |
| `app/src/main/java/com/thinkoff/tensorfold/ChatActivity.java` | Chat screen, streaming text, Stop, New chat, settings |
| `app/src/main/java/com/thinkoff/tensorfold/EngineBridge.java` | Java side of the engine bridge |
| `app/src/main/java/com/thinkoff/tensorfold/AgentTools.java` | On-device tools: timer, alarm, calendar event, text message, notes |
| `app/src/main/java/com/thinkoff/tensorfold/RichText.java` | Reply formatting: syntax-coloured code blocks, inline code, bold |
| `app/src/main/java/com/thinkoff/tensorfold/ModelDownloader.java`, `DownloadService.java` | In-app model download: pinned revision, SHA-256 per file, resume, retries, Wi-Fi only by default, foreground service |
| `app/src/main/java/com/thinkoff/tensorfold/DraftHeadBuilder.java` | Builds the draft head file on the phone after the download (port of the engine's `requant_mtp_nvfp4.py`, byte-identical output) |
| `app/src/main/assets/qwen4.manifest.json` | The model files, sizes and SHA-256 sums the app downloads |
| `app/src/main/java/com/thinkoff/tensorfold/SpeechLoop.java`, `SpeechText.java` | Hands-free voice: on-device recognition, speech output in chunks as tokens arrive |
| `app/src/main/cpp/chat_jni.c` | JNI bridge to the engine's C interface |
| `scripts/build-native.sh` | Builds the engine library from a pinned engine checkout, and the JNI library |
| `scripts/test-voice-text.sh`, `tests/` | Host-side test of the speech text splitting |
| `engine-pin.json` | Exact engine repository, branch and commit this app is built against |

---

## Build from Source

### Prerequisites

JDK 17 or newer, Android SDK 36, NDK 27.2, Zig 0.17.0, and an engine checkout at the commit in `engine-pin.json`.
The NPU library for Fast mode also needs Qualcomm's Hexagon SDK (6.7, under Qualcomm's own licence) to build; without
it the app still builds and Fast mode reads prompts on the GPU.

```sh
export ANDROID_HOME=...          # Android SDK
export ANDROID_NDK_HOME=...      # NDK 27.2
export ZIG=...                   # Zig 0.17.0
git clone -b android-0.4.0 https://github.com/ThinkOffApp/TensorFold ../TensorFold
git -C ../TensorFold checkout e0150fd557c4902a767e429ef53cc2d96cf357ea   # the commit in engine-pin.json
export TENSORFOLD_ENGINE_DIR=$PWD/../TensorFold
sh scripts/build-native.sh       # writes app/src/main/jniLibs/arm64-v8a/
# optional, Fast mode on the NPU: needs the Hexagon SDK and Docker (the SDK tools run in a linux/amd64
# container image named hexagon-cc:amd64, see the engine's vulkan_m1/hmx/build_skel.sh)
HEXAGON_SDK_ROOT=/path/to/Hexagon_SDK/6.7.0.0 sh ../TensorFold/vulkan_m1/hmx/build_skel.sh
cp ../TensorFold/vulkan_m1/hmx/build/libhmx_prefill_skel.so app/src/main/jniLibs/arm64-v8a/
./gradlew assembleDebug
```

Host checks (no phone needed):

```sh
./gradlew assembleDebug lintDebug
sh scripts/test-voice-text.sh
```

---

## Getting the Model onto the Phone

### In the app (default)

Open the app and tap **Download Model**. It needs 47 GB free for the model (43.7 GiB), 0.45 GB for the draft
head and 1 GB of margin. It:

- downloads the files of [`RadixArk/Qwen4-35B-A3B-NVFP4`](https://huggingface.co/RadixArk/Qwen4-35B-A3B-NVFP4)
  at the revision pinned in `app/src/main/assets/qwen4.manifest.json`, and checks each file's SHA-256;
- keeps going with the screen off or the app in the background (a notification shows progress and has a Pause button);
- uses Wi-Fi only, unless you turn on **Use mobile data** on the download card;
- retries a dropped connection 5 times on its own, and after a pause, an error or a restart of the phone
  **Resume** continues from where it stopped;
- then builds the draft head file (`mtp_experts_nvfp4.safetensors`) from the downloaded weights, once, on the phone.
  Without that file the app decodes one token per pass, slower than the numbers above.

After that the app runs fully offline.

### From a computer

The app reads the model from its own files folder on the phone:
`Android/data/com.thinkoff.tensorfold/files/model/`.

1. Download the model from [Hugging Face](https://huggingface.co/RadixArk/Qwen4-35B-A3B-NVFP4) on a computer.
2. Optionally make the draft head file on the computer with the engine's script (Python 3 with NumPy); otherwise
   the app makes it on the phone the first time you tap **Download Model**, which then only builds that file:

   ```sh
   python3 $TENSORFOLD_ENGINE_DIR/vulkan_m1/requant_mtp_nvfp4.py <model folder>
   ```
3. Copy the model folder to the phone over USB, for example with `adb push`.
4. Let the app read the folder. A folder pushed with `adb` belongs to the shell user and the app cannot open it
   until it is made readable:

   ```sh
   adb shell chmod -R o+rX /sdcard/Android/data/com.thinkoff.tensorfold/files/model
   ```

   Run this again after every copy or model update. Without it the app reports that the model folder cannot be read.

---

## Licences

Three licences apply to the code that ends up on the phone (the model has its own). GitHub's sidebar only shows the one for this repository.

| Part | Licence | Where it lives |
| --- | --- | --- |
| **The app** (UI, voice, build scripts) | **AGPL-3.0-only** | This repository, [`LICENSE`](LICENSE) |
| **The TensorFold engine** (runs the model) | **Apache License 2.0** | [ThinkOffApp/TensorFold](https://github.com/ThinkOffApp/TensorFold/tree/android-0.4.0), a fork of [ashhart/TensorFold](https://github.com/ashhart/TensorFold) |
| **The NPU kernels** (`libhmx_prefill_skel.so`, Fast mode) | MIT, adapted from [llama.cpp](https://github.com/ggml-org/llama.cpp) `ggml-hexagon`, notice kept | In the engine repository, `vulkan_m1/hmx/`. No Qualcomm SDK source is compiled in |
| **The model** (`Qwen4-35B-A3B-NVFP4`) | Apache License 2.0, by its authors | [Hugging Face](https://huggingface.co/RadixArk/Qwen4-35B-A3B-NVFP4), downloaded separately, never stored here |
| **Names and logos** | Not licensed | [`TRADEMARKS.md`](TRADEMARKS.md) |

The app code in this repository (everything under `app/`, `scripts/` and `tests/`, and the build files) is licensed
under the GNU Affero General Public License, version 3 only (AGPL-3.0-only). See `LICENSE`.

Copyright (C) 2026 ThinkOff.

Not covered by that licence:

- **The TensorFold engine.** The app loads the engine as libraries built from the pinned engine commit (not stored in
  this repository). The engine is licensed under the Apache License 2.0 by its authors, the TensorFold contributors. We
  do not relicense it.
- **The models.** Each model has its own licence.
- **Names and logos.** The LocalFrontier name and icon and the ThinkOff name and heart logo are not licensed under
  the AGPL. The TensorFold name and logo belong to the TensorFold project. The image files are in the repository so
  that the app builds. A redistributed or modified version must use its own name and artwork. See
  [`TRADEMARKS.md`](TRADEMARKS.md).

### Contributions

Pull requests, bug reports and suggestions are welcome. Contributions to this repository are accepted under the
repository's licence, AGPL-3.0-only. Changes to the engine itself belong in the
[engine repository](https://github.com/ThinkOffApp/TensorFold/tree/android-0.4.0).
