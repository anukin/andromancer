# Andromancer

**Build an app in your own words, right on Android.**

Describe what you need, check the preview, and pin the app to your Home screen. It runs offline inside Andromancer, with no separate APK or app store review. Your customer records stay on your device.

[Salon demo](https://nyorai.dev/andromancer/#walkthrough) · [Install](#install) · [Build from source](#build-from-source) · [Models](docs/models.md)

<p align="center">
  <a href="docs/screenshots/salon-request.png"><img src="docs/screenshots/salon-request.png" width="30%" alt="A request for a salon app linking clients, visits and invoices"></a>
  &nbsp;
  <a href="docs/screenshots/salon-discount.png"><img src="docs/screenshots/salon-discount.png" width="30%" alt="A preview showing how a 10% discount affects two saved invoices"></a>
  &nbsp;
  <a href="docs/screenshots/salon-visit.png"><img src="docs/screenshots/salon-visit.png" width="30%" alt="The saved visit still shows 70.00, with its two invoices now totaling 63.00"></a>
</p>

**Edit an app with saved records.** A salon owner edits the invoice formula to give a 10% discount. Before she applies it, Andromancer previews the total for the two saved invoices, **70.00 → 63.00**. The visit keeps its original price. The demo uses sample data on an Android emulator.

## Install

Download a signed APK from [Releases](https://github.com/anukin/andromancer/releases/latest) and open it on an ARM64 phone or emulator running Android 9 or later. Android asks you to allow installs from your browser or file manager the first time.

- **Hub** (`andromancer-hub-<version>.apk`) downloads models from Hugging Face.
- **Personal** (`andromancer-personal-<version>.apk`) has no Internet permission. You import a model file yourself.

Each release lists SHA-256 checksums in `SHA256SUMS.txt` and the signing certificate in its notes. You can also [build from source](#build-from-source).

## Make your first app

### Start without a model

Open **+ Create → Custom design → Costs**. Review the fields, tap **Create app**, and enter a few expenses. Andromancer calculates the total locally. Open the app’s menu and choose **Pin to Home screen** to give it a shortcut.

### Describe your own app

- **Hub** downloads models from Hugging Face. Tap **Browse models → Qwen3 1.7B → Download** for the smallest option. Allow 1.9 GB of free space. Leaving Hub pauses the download. You can resume it later.
- **Personal** has no Internet permission. Tap **On device**, choose a model, and import the [matching GGUF file](docs/models.md#supported-files) from local storage.

Both editions support Qwen3 1.7B, 4B and 8B, plus DroidSenior 7B. You can install Hub and Personal side by side. Each keeps its own apps, records and models.

When the model is ready, tap **Done → + Create → Custom design** and try this request.

> Create a reading journal with title, author and pages read. Show the total pages read.

Tap **Preview**, check the design, then tap **Create app**. Enter **32** and **17** pages. The journal should show **49**. The journal keeps working if you remove the model.

For related records like clients and visits, try **Linked screens** or **Build a business app**. Qwen can suggest fields for both. Tap the model name to switch models or choose **On device** for built-in rules.

## How it works

- **Design.** The local model gets your request and relevant design details. Andromancer validates the fields, formulas and actions before showing a preview. Generation can reach a 50-second limit. Try a shorter request or a sample design.
- **Runtime.** Kotlin runs the app and saves records in SQLite. The model doesn’t receive those records when designing an app. Generated apps cannot install code, request permissions or run arbitrary SQL.
- **Downloads.** Hugging Face and its file hosts see the file you request and connection metadata. Hub keeps prompts and records out of these requests and checks the file size and SHA-256 before use.

Review what you share through widgets and exports. Back up important records before uninstalling or clearing storage.

## Build from source

<details>
<summary><strong>Prerequisites for macOS and Linux</strong></summary>

- Set `JAVA_HOME` to your JDK and `ANDROID_HOME` to the Android SDK. The builds were tested with Android Studio’s JDK 25.
- Install Android SDK Platform 37.1, Build Tools 36.0.0, command-line tools (including `apkanalyzer`) and NDK 28.2.13676358.
- Put CMake, Ninja, Python 3, OpenSSL, curl, tar, shasum and GNU timeout on your `PATH`. On macOS, use GNU coreutils for `timeout`.

</details>

From the repository root, build the native inference library and both editions. The first build downloads a pinned llama.cpp archive and Gradle dependencies.

```sh
sh scripts/build-inference.sh
./gradlew -PphoneInference=true -PqwenTrial=true -Pa2uiPersonal=true \
  :launcher:assemblePersonal :launcher:assembleHub
```

Sign the edition you want. Each command verifies the APK and prints its checksum.

```sh
sh scripts/sign-personal.sh --hub      # build/phone/andromancer-hub-0.58.apk
sh scripts/sign-personal.sh --widgets  # build/phone/andromancer-personal-0.58.apk
```

Install the signed APK from `build/phone/` on your test device. Keep the signing key in `.local/personal-signing/` private and reuse it for updates. To publish signed APKs from GitHub Actions, see [Releasing](docs/releasing.md).

<details>
<summary><strong>Tests, lint and build notes</strong></summary>

```sh
./gradlew -PphoneInference=true -PqwenTrial=true -Pa2uiPersonal=true \
  :launcher:testDebugUnitTest :launcher:lintPersonal :launcher:lintHub
python3 -B -m unittest discover -s tests -v
```

For a JVM-only check without native inference, run `./gradlew :launcher:testDebugUnitTest` with Android SDK Platform 36 installed.

- When upgrading an older checkout, rebuild the native library before signing. The [APK verifier](scripts/verify_personal.py) checks the pinned version and relative paths in native diagnostics.
- On Apple Silicon, the upstream ARM feature probe can print `unknown target CPU 'armv8-a'` while cross-compiling. Check the build exit code and signed APK verification.
- Debug builds include experimental Home and Mac developer tools. Personal (`dev.andromancer.launcher.personal`) and Hub (`dev.andromancer.launcher.personal.hub`) exclude them.

</details>

## Explore the code

[Android runtime](launcher/src/main/java/dev/andromancer/launcher) · [Local inference](launcher/src/main/cpp/inference.cpp) · [Add a model](docs/models.md#adding-a-model-to-the-source) · [JVM tests](launcher/src/test) · [Android tests](launcher/src/androidTest)

Andromancer is licensed under [Apache 2.0](LICENSE). The APK includes the MIT license for [llama.cpp b6000](https://github.com/ggml-org/llama.cpp/tree/b6000). The Gradle wrapper, [dependencies](launcher/build.gradle.kts) and separately downloaded model weights retain their own licenses.
