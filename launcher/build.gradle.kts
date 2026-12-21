plugins {
    id("com.android.application") version "9.1.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

val qwenTrial = providers.gradleProperty("qwenTrial").orNull == "true"
val a2uiPreview = providers.gradleProperty("a2uiPreview").orNull == "true"
val a2uiTrial = providers.gradleProperty("a2uiTrial").orNull == "true"
val a2uiPersonal = providers.gradleProperty("a2uiPersonal").orNull == "true"
val interactive = a2uiTrial || a2uiPersonal
val phoneInference = providers.gradleProperty("phoneInference").orNull == "true"
check(!a2uiPreview || !interactive) { "Choose the sample preview or the interactive renderer." }
check(!a2uiPersonal || phoneInference) { "Personal requires -PphoneInference=true." }

android {
    namespace = "dev.andromancer.launcher"
    if (a2uiPreview || interactive) {
        compileSdk { version = release(37) { minorApiLevel = 1 } }
    } else {
        compileSdk = 36
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.andromancer.launcher"
        minSdk = 28
        targetSdk = 35
        versionCode = 12
        versionName = "0.13"
        buildConfigField("boolean", "QWEN_TRIAL", qwenTrial.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    if (interactive) {
        sourceSets.getByName("debug").kotlin.directories.add("src/a2uiTrial/java")
        sourceSets.getByName("testDebug").kotlin.directories.add("src/a2uiTrialTest/java")
        sourceSets.getByName("androidTest").kotlin.directories.add("src/a2uiTrialAndroidTest/java")
    } else if (a2uiPreview) {
        sourceSets.getByName("debug").kotlin.directories.add("src/a2ui/java")
        sourceSets.getByName("androidTest").kotlin.directories.add("src/a2uiTest/java")
    } else {
        sourceSets.getByName("debug").kotlin.directories.add("src/noA2ui/java")
    }
    if (a2uiPersonal) {
        sourceSets.getByName("debug").apply {
            kotlin.directories.add("src/widgets/java")
            res.directories.add("src/widgets/res")
        }
        sourceSets.getByName("testDebug").kotlin.directories.add("src/widgetTests/java")
        sourceSets.getByName("androidTest").kotlin.directories.add("src/widgetAndroidTests/java")
    }
    sourceSets.getByName("release").kotlin.directories.add("src/noA2ui/java")
    sourceSets.getByName("androidTest").assets.directories.add("src/test/resources")
    // The personal APK never compiles the system launcher, package monitor or alarm receiver.
    for (variant in listOf("debug", "release")) {
        sourceSets.getByName(variant).kotlin.directories.add("src/home/java")
        sourceSets.getByName(variant).kotlin.directories.add("src/noHub/java")
    }
    if (phoneInference) {
        buildTypes.create("personal") {
            applicationIdSuffix = ".personal"
            versionNameSuffix = "-personal"
            manifestPlaceholders["personalLabel"] = "Andromancer Personal"
            isDebuggable = false
            ndk.abiFilters.add("arm64-v8a")
        }
        sourceSets.getByName("personal").kotlin.directories.add("src/release/java")
        sourceSets.getByName("personal").kotlin.directories.add(if (a2uiPersonal) "src/a2uiTrial/java" else "src/noA2ui/java")
        sourceSets.getByName("personal").apply {
            kotlin.directories.add("src/noHub/java")
            if (a2uiPersonal) {
                manifest.srcFile("src/widgets/AndroidManifest.xml")
                kotlin.directories.add("src/widgets/java")
                res.directories.addAll(listOf("src/widgets/res", "src/widgets/provider"))
            } else {
                kotlin.directories.add("src/noWidgets/java")
            }
        }
        // A separate installation. Personal never compiles the network transport.
        if (a2uiPersonal) {
            buildTypes.create("hub") {
                applicationIdSuffix = ".personal.hub"
                manifestPlaceholders["personalLabel"] = "Andromancer Hub"
                buildConfigField("boolean", "QWEN_TRIAL", "true")
                isDebuggable = false
                ndk.abiFilters.add("arm64-v8a")
            }
            sourceSets.getByName("hub").apply {
                kotlin.directories.addAll(listOf("src/personal/java", "src/release/java",
                    "src/widgets/java", "src/a2uiTrial/java", "src/hubProvider/java"))
                res.directories.addAll(listOf("src/personal/res", "src/widgets/res", "src/widgets/provider"))
            }
            // Exercise the same transport on the JVM without adding networking to a shipped offline APK.
            sourceSets.getByName("testDebug").kotlin.directories.addAll(listOf("src/hub/java", "src/hubTest/java"))
        }
        // The trial has its own data directory and no Home widget provider.
        if (a2uiTrial) {
            buildTypes.create("a2uiTrial") {
                applicationIdSuffix = ".personal.a2ui"
                manifestPlaceholders["personalLabel"] = "Andromancer A2UI"
                isDebuggable = false
                ndk.abiFilters.add("arm64-v8a")
            }
            sourceSets.getByName("a2uiTrial").apply {
                kotlin.directories.add("src/noHub/java")
                manifest.srcFile("src/personal/AndroidManifest.xml")
                res.directories.add("src/personal/res")
                kotlin.directories.addAll(listOf("src/personal/java", "src/release/java", "src/noWidgets/java"))
            }
        }
        val nativeDir = rootProject.file(".local/inference")
        check(nativeDir.resolve("jni/arm64-v8a/libandromancer.so").isFile &&
            nativeDir.resolve("assets/llama-license.txt").isFile) { "Run sh scripts/build-inference.sh first." }
        sourceSets.getByName("main").jniLibs.directories.add(nativeDir.resolve("jni").path)
        sourceSets.getByName("main").assets.directories.add(nativeDir.resolve("assets").path)
        if (providers.gradleProperty("phoneTrials").orNull == "true") {
            sourceSets.getByName("androidTest").kotlin.directories.add("src/phoneTrials/java")
            if (qwenTrial) sourceSets.getByName("androidTest").kotlin.directories.add("src/phoneTrials/qwen")
            if (qwenTrial && interactive) sourceSets.getByName("androidTest").kotlin.directories.add("src/layoutTrials/java")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

if (a2uiPersonal) for (edition in listOf("personal", "hub")) {
    androidComponents.onVariants(androidComponents.selector().withBuildType(edition)) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(57)
            output.versionName.set("0.58-$edition")
        }
    }
}

if (a2uiTrial && phoneInference) {
    androidComponents.onVariants(androidComponents.selector().withBuildType("a2uiTrial")) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(16)
            output.versionName.set("0.17-a2ui")
        }
    }
}

dependencies {
    implementation("com.google.code.gson:gson:2.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    if (a2uiPersonal) add("hubImplementation", "com.squareup.okhttp3:okhttp:4.12.0")
    if (a2uiPreview || interactive) {
        val version = "1.0.0-alpha03"
        val targets = buildList {
            add("debug")
            if (a2uiTrial && phoneInference) add("a2uiTrial")
            if (a2uiPersonal) addAll(listOf("personal", "hub"))
        }
        for (target in targets) {
            for (artifact in listOf("compose-runtime", "compose-ui")) {
                add("${target}Implementation", "androidx.a2ui.compose:$artifact:$version")
            }
            add("${target}Implementation", "androidx.a2ui:a2ui-model:$version")
            add("${target}Implementation", "androidx.a2ui:a2ui-engine:$version")
        }
        if (a2uiPreview) debugImplementation("androidx.a2ui.compose:compose-ui-tooling-preview:$version")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
