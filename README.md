# Andromancer

Describe a small app, preview it and use it on Android. Try a reading list, a stock counter or a form for recording salon visits. Apps live inside Andromancer. You can pin a shortcut to the Android Home screen.

Andromancer Personal is an offline prototype. The built-in rules work without a model. A local GGUF model can propose a design, which Kotlin validates before showing a preview. The runtime supports a bounded set of forms, formulas, relationships, reports and actions. Generated apps share the host runtime. They cannot install code, invent permissions or run SQL supplied by a model.

## Build Personal

Use an ARM64 Android device or emulator running Android 9 or newer. Start with sample data. This repository contains source only.

The shell scripts target macOS or Linux. Set `JAVA_HOME` to a JDK and `ANDROID_HOME` to an Android SDK. The build was tested with the Android Studio JDK 25. Install Android SDK Platform 37.1, Build Tools 36.0.0, command-line tools (including `apkanalyzer`), NDK 28.2.13676358, CMake, Ninja, Python 3, OpenSSL, curl, tar, shasum and GNU timeout. On macOS, put the GNU coreutils binaries on your PATH.

```sh
sh scripts/build-inference.sh
./gradlew -PphoneInference=true -PqwenTrial=true -Pa2uiPersonal=true \
  :launcher:assemblePersonal :launcher:testDebugUnitTest :launcher:lintPersonal
sh scripts/sign-personal.sh --widgets
```

The first build downloads a pinned llama.cpp archive and Gradle dependencies. The signing script creates a local trial key in `.local/personal-signing/`, checks the signed APK and writes `build/phone/andromancer-personal-0.57.apk`. Keep that key private and reuse it for updates. The scripts do not install anything on a phone.

For a JVM-only check without building llama.cpp, use `./gradlew :launcher:testDebugUnitTest` with Android SDK Platform 36 installed. Debug builds include experimental Home and Mac developer tools. Use the Personal APK for the offline experience.

## Try it

1. Open **+ Create**, ask for “a shopping list with add and remove”, then preview the result.
2. Check the design and tap **Create app**. Add an item and reopen the app to see the saved record.
3. For model-assisted creation, open **On device** and import an exact GGUF file. Choose **+ Create → Custom design** to describe a form. Review its fields before saving.

See [the model definitions](launcher/src/main/java/dev/andromancer/launcher/LocalInference.kt) for the exact byte counts and SHA-256 digests of DroidSenior 7B and Qwen3 8B. A matching filename alone is insufficient. A model needs space for its private copy and enough free RAM at runtime. A slow request can time out. Keep the app open during generation.

## Local data

Personal has no Internet permission. Records live in a local SQLite database. Design generation uses the request and relevant design context. Review any data you choose to expose through a widget, export or system share sheet. Keep a backup before uninstalling or clearing app storage.

## Source and licensing

- [Android runtime and screens](launcher/src/main/java/dev/andromancer/launcher)
- [Local inference bridge](launcher/src/main/cpp/inference.cpp)
- [JVM tests](launcher/src/test) and [Android tests](launcher/src/androidTest)
- [APK checks](scripts/verify_personal.py)

Andromancer source is licensed under [Apache 2.0](LICENSE). The Gradle wrapper retains its upstream license. The native build uses [llama.cpp b6000](https://github.com/ggml-org/llama.cpp/tree/b6000) and includes its MIT license in the APK. Android and JVM dependencies are listed in [the build file](launcher/build.gradle.kts) and retain their own licenses. Model weights are obtained separately and are subject to their respective terms.
