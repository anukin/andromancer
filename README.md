# Andromancer

Build and run small apps on an Android phone. Describe a form, check the proposed fields and layout, then save it. Andromancer keeps the design and records on the device. You can edit the app later or pin a shortcut to the Android Home screen.

For example, ask for “a reading journal with title, author and pages read. Show the total pages read.” Enter two books and the journal can calculate the total locally, even after you remove the model.

## Choose an edition

| | Personal | Hub |
| --- | --- | --- |
| Get a model | Import an exact local GGUF | Download from Hugging Face or import a GGUF |
| Internet permission | Absent | Present for model downloads |
| Generate and use apps offline | Yes | Yes, after obtaining a model |
| Android package | `dev.andromancer.launcher.personal` | `dev.andromancer.launcher.personal.hub` |

Both editions include built-in rules for simple apps that work without a model. The two packages install side by side and have separate private storage. Installing Hub leaves Personal, its records and its models in place. There is no automatic transfer between editions.

## Try it

Choose the path for the edition you installed.

- In **Hub**, tap **Browse models**, review the file and choose **Download**. Try Qwen3 1.7B first for the smallest download. Keep Hub open. You can pause and resume later.
- In **Personal**, tap **On device**, choose the matching model, then import the exact file from local storage. See [model files and checksums](docs/models.md).

Once a model is ready, choose **Done → + Create → Custom design**. Describe the fields and any totals. Check the preview and choose **Create app**. Tap the current model at the top of the screen to switch. **On device** returns to the built-in rules.

Use **Linked screens** or **Build a business app** for related records. Qwen can propose fields for those workflows. Review prices, calculations and example data before relying on a design. Start with synthetic data on this prototype.

## Build from source

Use an ARM64 Android device or emulator running Android 9 or newer. The repository contains source only.

The scripts target macOS or Linux. Set `JAVA_HOME` to a JDK and `ANDROID_HOME` to an Android SDK. The build was tested with the Android Studio JDK 25. Install Android SDK Platform 37.1, Build Tools 36.0.0, command-line tools (including `apkanalyzer`), NDK 28.2.13676358, CMake, Ninja, Python 3, OpenSSL, curl, tar, shasum and GNU timeout. On macOS, put the GNU coreutils binaries on your PATH.

```sh
sh scripts/build-inference.sh
./gradlew -PphoneInference=true -PqwenTrial=true -Pa2uiPersonal=true \
  :launcher:assemblePersonal :launcher:assembleHub :launcher:testDebugUnitTest \
  :launcher:lintPersonal :launcher:lintHub
python3 -B -m unittest discover -s tests -v
sh scripts/sign-personal.sh --widgets
sh scripts/sign-personal.sh --hub
```

The first build downloads a pinned llama.cpp archive and Gradle dependencies. The signing script creates a local trial key in `.local/personal-signing/`, verifies the signed package and writes `build/phone/andromancer-personal-0.58.apk` or `build/phone/andromancer-hub-0.58.apk`. Keep the key private and reuse it for updates. These commands leave installation to you.

When upgrading an older checkout, rebuild the inference library before signing. The verifier checks that native diagnostics use relative source paths and report the pinned llama.cpp version. On Apple Silicon the upstream ARM feature probe can print `unknown target CPU 'armv8-a'` while cross-compiling. Check the build exit code and the signed archive verification.

For a JVM-only check without native inference, use `./gradlew :launcher:testDebugUnitTest` with Android SDK Platform 36 installed. Debug builds include experimental Home and Mac developer tools. The two editions above exclude those tools.

## How it works

- A local model proposes a structured design. Kotlin checks it against the supported fields, formulas, relationships and actions before rendering a preview. A request can fail validation or reach a time limit.
- Generated apps run inside Andromancer. They cannot install code, request new permissions or run arbitrary SQL supplied by a model.
- The runtime saves records in local SQLite storage. App design generation uses the request and relevant design context. The model download code accepts a catalog entry and a byte offset. It has no inputs for records or prompts.
- Hub contacts Hugging Face and its file delivery hosts for downloads you initiate. They can see the requested file and ordinary network metadata. Personal has no Internet permission. Review anything you choose to expose through a widget, export or share sheet. Keep a backup before uninstalling or clearing storage.

## Source and licensing

- [Android runtime and screens](launcher/src/main/java/dev/andromancer/launcher)
- [Local inference bridge](launcher/src/main/cpp/inference.cpp)
- [JVM tests](launcher/src/test) and [Android tests](launcher/src/androidTest)
- [APK checks](scripts/verify_personal.py)

Andromancer source is licensed under [Apache 2.0](LICENSE). The Gradle wrapper retains its upstream license. The native build uses [llama.cpp b6000](https://github.com/ggml-org/llama.cpp/tree/b6000) and includes its MIT license in the APK. Android and JVM dependencies are listed in [the build file](launcher/build.gradle.kts) and retain their own licenses. Model weights are obtained separately and are subject to their respective terms.
