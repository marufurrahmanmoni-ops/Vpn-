# PocketMed AI (Android)

PocketMed AI is an offline-first medical information assistant for Android. It runs Google's **MedGemma 2** model on the phone through Google's **LiteRT-LM** runtime. After the model has been downloaded, chats, attachments and inference stay on the device.

> PocketMed AI gives general health information. It does not diagnose, prescribe or replace a clinician. In an emergency, call **999** (Bangladesh) or your local emergency number.

Developer: **Md.Marufur Rahman Moni** (shown with photo on the About screen).

Status: **v0.3.0, phases 1 and 2** of the roadmap (research, architecture, model manager, real on-device inference, chat). Later phases are listed under [Not yet implemented](#not-yet-implemented).

---

## 1. Research findings (verified, not assumed)

Everything below was checked against the live sources while building. Nothing was taken from memory.

| Item | Finding |
|---|---|
| Primary model | `litert-community/medgemma-2-e4b-it-litert-lm` → `medgemma-2-e4b-it.litertlm`, **4,692,606,976 bytes**. The repo is **gated**: you must accept Google's Health AI Developer Foundations terms on Hugging Face and use an access token. Without one, file requests return HTTP 401. |
| Pixel NPU build | `medgemma-2-e4b-it_Google_Tensor_G6.litertlm`, 6,095,038,704 bytes, in the same repo. It only works on Tensor G6, and the app marks it experimental. |
| Base model | `google/medgemma-2-E4B-it`: any-to-any, Gemma 4 architecture, takes text, image and audio input. |
| MedGemma 2 26B (A4B MoE) | `google/medgemma-2-26B-A4B-it` exists **only as Transformers weights**. There is **no LiteRT-LM build**, so it cannot run in this app. The Model Manager says so instead of offering a download that would fail. |
| **Free MedGemma (no login)** | `rajpraz/medgemma-1.5-4b-it-litert` → `medgemma-1.5-4b-it_q4_block32_ekv2048.litertlm`, 2,583,871,056 bytes, **not gated**. A community mirror of the official (gated) `litert-community/MedGemma-1.5-4B-IT` file: same name, same exact size, and its card says it is unmodified. I could not compare the hash with the official file, because Google hides the hash of gated files. The app pins the download to commit `2535656a…` and SHA-256 `6778edd3…e6bf51`, so the mirror owner cannot swap the file later. MedGemma 1.5 4B is older than MedGemma 2 and this file is **text only**, with a 2048-token context. The HAI-DEF terms allow redistribution, and the app asks the user to accept them before downloading. No ungated MedGemma 2 build exists. |
| **DeepSeek (free, no login)** | DeepSeek's newest models, **V4 / V4.1** (`deepseek-ai/DeepSeek-V4.1-Flash`: **763 billion parameters**, MIT), are open and free but **cannot run on any phone**. The newest official DeepSeek models small enough are the **R1 Distill** models, converted to LiteRT-LM by litert-community, MIT licence, ungated: `DeepSeek-R1-Distill-Qwen-1.5B_multi-prefill-seq_q8_ekv4096.litertlm` (1,833,451,520 bytes, sha256 `69b35f01…8c1295`) and `DeepSeek-R1-Distill-Qwen-7B_q4_block32_ekv4096.litertlm` (4,533,698,560 bytes, sha256 `09588010…a914ec`, 12 GB phones). Both are pinned to a commit, because litert-community replaced the 7B file once before. Community "DeepSeek-V4-Pro-Qwen3.5" distills exist but were not made by DeepSeek, and their own card reports they fail on LiteRT-LM 0.20's GPU, so they are not offered. |
| Ungated fallback | `litert-community/gemma-4-E2B-it-litert-lm` → `gemma-4-E2B-it.litertlm`, 2,588,147,712 bytes, sha256 `181938105e0e…b97139a63c`. A general-purpose model, not medically tuned, and labelled that way in the app. |
| Integrity | The Hugging Face tree API (`/api/models/{repo}/tree/main`) returns each file's `lfs.oid`, which is its SHA-256. The downloader checks against it. `.litertlm` files start with the magic bytes `LITERTLM`, and the app also checks that header. |
| Runtime | `com.google.ai.edge.litertlm:litertlm-android:0.20.1`. I checked the API with `javap` against the published AAR and JVM jar: `Engine`, `EngineConfig`, `Backend.CPU/GPU/NPU`, `ConversationConfig(initialMessages=…)`, `sendMessageAsync(): Flow<Message>`, `Content.ImageFile`, `Content.AudioBytes`, `cancelProcess()`, `getBenchmarkInfo()`. The GPU backend needs `uses-native-library libOpenCL.so` in the manifest. |
| "PocketClaw" | Two projects share similar names. **PokeClaw** ([github.com/agents-io/PokeClaw](https://github.com/agents-io/PokeClaw)) runs Gemma 4 locally through LiteRT-LM, so its approach informed this app. **PocketClaw** on F-Droid ([com.lord1egypt.pocketclaw](https://f-droid.org/packages/com.lord1egypt.pocketclaw)) talks to a *remote* LLM, so it is not an on-device reference. No code was copied from either. |
| Official guide | [developers.google.com/edge/litert-lm/android](https://developers.google.com/edge/litert-lm/android) |

## 2. What is implemented

**Model Manager**
- **Free MedGemma download with no Hugging Face account** (MedGemma 1.5 4B, 2.6 GB, text only). MedGemma 2 still needs a free Hugging Face account and token.
- **DeepSeek R1 Distill 1.5B and 7B**, free, no login, labelled "general, not medical". Each card shows in red what went wrong when it was tested (see Testing).
- Before any MedGemma download, the app shows Google's HAI-DEF licence and asks the user to agree.
- Catalog with RAM and storage compatibility checks per model (MedGemma 2 E4B needs at least 8 GB of phone RAM; 12 GB recommended).
- Hugging Face token, stored encrypted with an Android Keystore AES-256-GCM key and verified with `whoami`. The app links to the licence page.
- Background download using WorkManager in a foreground service. Shows progress, speed and ETA. Pause/resume uses HTTP Range on the kept `.part` file, retries network errors, can be restricted to Wi-Fi, and checks free space first.
- After download, the app verifies the header and the **SHA-256 against the Hub's LFS hash**, then installs the file.
- Import a `.litertlm` file from storage (header check, plus a hash check when the file matches a catalog entry). Delete a model and switch the active model.

**Inference (real, not simulated)**
- LiteRT-LM engine with backend order NPU → GPU → CPU (or a fixed backend chosen in Settings). If a backend fails, the next one is tried.
- Streaming replies. Stop button using `cancelProcess()`, which keeps the partial reply. Regenerate, and edit-and-resend.
- Multi-turn history rebuilt with `initialMessages`, trimmed to a context budget based on the performance mode and device RAM.
- Image input (camera, gallery, PDF pages rendered to images) and audio input (recordings, or audio files decoded to 16 kHz mono, up to 30 s). Each modality is only sent when the active model supports it.
- Generation stats come from the runtime's own benchmark data: time to first token, prefill and decode speed. Where a value isn't available, the screen says "not available" rather than inventing one.
- Hides reasoning sections: DeepSeek 1.5B writes reasoning with no opening tag, then `</think>`; DeepSeek 7B's reasoning arrives as empty chunks; generic `<think>…</think>` is also handled. DeepSeek models get at least 2,048 tokens of reply length, because they used 1,000–1,400 tokens reasoning in tests.
- Hides MedGemma's internal reasoning section (`<unused94>thought … <unused95>`), which MedGemma 1.5 writes before many answers. The chat shows "Thinking…" meanwhile. If the reply length runs out during reasoning, the app says so instead of showing raw reasoning.
- Never asks the runtime for more context than the model file supports (2048 tokens for MedGemma 1.5). A reply never takes more than half the context.
- Safety system prompt: no diagnosis or prescribing, separates extracted, calculated and interpreted values, treats document content as untrusted, never invents unreadable values, and replies in Bengali when asked in Bengali.
- Emergency keyword detector (English and Bengali) shows a banner with a 999 dial button. It has a separate self-harm path.

**Attachments** (the "+" menu: camera, gallery, files, record audio, import report, import imaging)
- Images and PDFs are passed to the model as images.
- Text formats (TXT, CSV, HTML, JSON, XML, YAML, FHIR JSON) and Office formats (DOCX, XLSX, ODT, ODS) have their text extracted.
- **Preprocessing honesty:** each attachment records how it was prepared ("PDF page rendered as image", "text extracted from DOCX", …), and the UI shows this. Unsupported formats (DICOM, legacy DOC/XLS, RTF) are **rejected with a clear message**. They are never silently passed through.
- Attachment manager: rename, delete, preview (zoom, rotate, pages) and text search with highlighting.

**UI** (Jetpack Compose, Material 3)
- Onboarding: language, disclaimer acceptance, device check, privacy.
- Chat with drawer (search, pin, rename, delete). Markdown rendering for tables, code, lists and math blocks.
- Screens: Model Manager, Device Check, Performance (measured values only), Settings, Privacy, About (developer name and photo), Licences.
- Themes: System, Light, Dark, AMOLED, plus dynamic colour and font scaling.
- **Full English and Bengali (বাংলা) translation**, using per-app language.

**Privacy and security**
- No analytics and no cloud inference. INTERNET is used only for model downloads, HTTPS only.
- Chat titles and messages are encrypted at rest (AES-256-GCM, key in Android Keystore).
- Optional biometric or device-credential app lock. It re-locks after 60 s in the background and blocks screenshots while the lock is on.
- `allowBackup=false`, and the data-extraction rules exclude everything.
- Sharing a message asks for consent first.
- "Delete everything" wipes chats, attachments, models, settings and the encryption key.

## 3. Not yet implemented

These are later phases of the roadmap. The app does not pretend to have them.

- OCR (ML Kit) for scanned reports. For now, a photographed report is sent to the model as an image.
- RAG and an on-device medical knowledge base.
- DICOM decoding.
- Agent tools (reminders, calculators, unit conversion).
- MedASR or another offline speech-to-text model. Today audio goes straight to MedGemma's own audio input.
- Encrypted backup/export, image cropping, health-record timeline.
- MedGemma 2 26B, which needs a LiteRT-LM build that Google does not publish.

## 4. Build

Requirements: JDK 21, Android SDK with `platforms;android-37.2` and `build-tools;37.0.0`.

```bash
cd pocketmed
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

- APK output: `app/build/outputs/apk/release/app-release.apk`. A prebuilt copy is in [`apk/`](apk/) with its SHA-256 in `apk/SHA256SUMS.txt`.
- Only the `arm64-v8a` ABI is built, and `minSdk` is 29 (Android 10).
- Signing: `keystore/dev-signing.keystore` is a **development key committed on purpose**, so every build installs over the previous one. It protects nothing. For a store release, set `PM_KEYSTORE`, `PM_KEYSTORE_PASSWORD`, `PM_KEY_ALIAS` and `PM_KEY_PASSWORD` as Gradle properties to use your own key.
- CI: `.github/workflows/pocketmed-build.yml` runs the tests, lint and both APK builds.

### Using MedGemma
**Free, no account:** open Model Manager, choose **MedGemma 1.5 4B — free, no login**, press Download and accept the licence. That's all.

**MedGemma 2 (newer, also reads images and audio):**
1. On huggingface.co, open `litert-community/medgemma-2-e4b-it-litert-lm` and accept the licence.
2. Create a **read** access token.
3. In the app, open Model Manager, paste the token and press Verify, then download **MedGemma 2 E4B** (4.7 GB; Wi-Fi recommended).

## 5. Testing (what was actually run)

| Check | Result |
|---|---|
| Unit tests (`testDebugUnitTest`) | **29/29 passed**: downloader with resume, 401, 416 and size mismatch (6), logic tests for emergency detection, context fitting, prompt, tree parsing, SHA-256, catalog including mirror pinning, WAV and resampling (12), Markdown parser (2), reasoning filter including DeepSeek formats (9) |
| Android Lint | 0 errors |
| Release APK | Built, 16 KB zipalign check passed, v2 signature, minSdk 29 / target 37, arm64-v8a |
| Real inference | `tools/inference-check` runs the **same LiteRT-LM calls as the app** on the JVM build of the runtime with Gemma 4 E2B on CPU (x86 host). Streaming, history through `initialMessages`, image input (it correctly read "Haemoglobin: 10.2 g/dL" from a generated image), `cancelProcess()` and benchmark info all worked. That run also caught a Stop-button bug, which is now fixed. |
| Free MedGemma 1.5, real run | Downloaded from the pinned commit; the SHA-256 matched the pinned value. Loaded text-only on CPU (x86 host, about 8 tokens/s decode). It gave sensible answers in English and Bengali (blood pressure 150/95, fever with sore throat). Each answer recommended seeing a doctor and gave no diagnosis. The reasoning filter hid 1,452 characters of internal reasoning from the Bengali reply. Note: a 4-bit model can make small language slips; one Bengali reply contained two stray Korean characters. |
| DeepSeek R1 1.5B, real run | SHA-256 matched. CPU on the x86 host: about 14 tokens/s. **Quality was poor:** the English blood-pressure answer gave wrong "normal" values (115/80–145/75), and the Bengali answer was repeated nonsense. The app marks it experimental and shows this warning. |
| DeepSeek R1 7B, real run | SHA-256 matched. About 7 tokens/s on the x86 host. Clear English answer, but it called 150/95 "stage 1" (current guidelines: stage 2). It misread the Bengali fever question as muscle pain and answered in English. The app shows this warning. **For Bengali and medical questions, MedGemma is the better choice.** |
| Download integrity | A real 2.6 GB model download matched the Hub's LFS SHA-256. |

**Not tested:** the app has **not run on a physical Android phone or emulator** yet, so phone speeds, GPU and NPU backends and the UI flow are unverified. The gated MedGemma download was not tested because no licence-accepted token was available. The x86 benchmark numbers (about 21 tokens/s decode) say nothing about phone performance and are not shown in the app.

Run the inference check yourself:
```bash
cd pocketmed/tools/inference-check
gradle run --args="/path/to/model.litertlm"               # needs JDK 25 (the runtime jar targets Java 25)
gradle run --args="/path/to/medgemma-1.5.litertlm --text-only"   # text-only models
```

## 6. Project layout

```
app/src/main/java/com/moni/pocketmed/
  core/        security (Keystore crypto), settings (DataStore), device info
  data/        Room database (encrypted chats, attachments)
  model/       catalog, Hugging Face API, resumable downloader, worker, repository
  inference/   LiteRT-LM engine, loader, context window, safety prompt, emergency detector
  attach/      attachment processing (images, PDF, Office, audio)
  ui/          Compose screens (chat, models, onboarding, settings, privacy, about, ...)
```

## Licence notes

MedGemma is subject to Google's **Health AI Developer Foundations** terms, and Gemma models to the **Gemma** terms. Users accept these on Hugging Face themselves. The app does not redistribute model weights.
