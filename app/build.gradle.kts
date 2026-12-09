plugins {
    id("com.android.application") version "9.2.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

val moonshineArchive = configurations.create("moonshineArchive") {
    isCanBeConsumed = false
    isTransitive = false
}
val ortArchive = configurations.create("ortArchive") {
    isCanBeConsumed = false
    isTransitive = false
}

// Keep the SDK's Java/JNI and models, but do not package its SME2-crashing ORT.
val moonshineWithoutOrt by tasks.registering(Zip::class) {
    from(moonshineArchive.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        exclude("jni/**/libonnxruntime.so")
    }
    destinationDirectory.set(layout.buildDirectory.dir("generated/moonshine"))
    archiveFileName.set("moonshine-voice-no-ort.aar")
}

val fixedOrtNative by tasks.registering(Sync::class) {
    from(ortArchive.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        include("jni/arm64-v8a/libonnxruntime.so")
        eachFile { path = "arm64-v8a/libmimi_ort_backend.so" }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("generated/fixed-ort"))
}

android {
    namespace = "jp.mimishiori.phaseone"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "jp.mimishiori.phaseone"
        minSdk = 37
        targetSdk = 37
        versionCode = 21
        versionName = "0.1.20-poc"
        manifestPlaceholders["appLabel"] = "みみしおり"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                targets += listOf("mimi", "onnxruntime")
                providers.gradleProperty("mimiRuntimeDir").orNull?.let {
                    arguments += "-DMIMI_RUNTIME_DIR=$it"
                }
            }
        }
    }

    buildTypes {
        create("pixel7Debug") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            applicationIdSuffix = ".pixel7"
            versionNameSuffix = "-pixel7"
            manifestPlaceholders["appLabel"] = "みみしおり Pixel 7 デバッグ"
        }
    }

    buildFeatures { compose = true }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/fixed-ort").get().asFile)
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    packaging {
        jniLibs.pickFirsts += "**/libc++_shared.so"
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("pixel7Debug")) {
        it.minSdk = 36
    }
}

tasks.named("preBuild") { dependsOn(fixedOrtNative) }

dependencies {
    add(moonshineArchive.name, "ai.moonshine:moonshine-voice:0.1.6@aar")
    add(ortArchive.name, "com.microsoft.onnxruntime:onnxruntime-android:1.24.3@aar")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(files(moonshineWithoutOrt.flatMap { it.archiveFile }))
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.10.0")
    implementation("androidx.work:work-runtime:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // Androidの単体テスト用android.jarはorg.jsonをモックするため、履歴の実データを読むテストには実装を使う。
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test>().configureEach {
    System.getenv("MIMI_HOST_JNI")?.let { jvmArgs("-Djava.library.path=$it") }
}
