import org.gradle.api.tasks.Sync
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.aboutlibraries)
}

// Only this personal-use credential is embedded; never package the .env file itself.
val tavilyKey = providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull
    ?.lineSequence()?.firstOrNull { it.trimStart().startsWith("TAVILY_API_KEY=") }
    ?.substringAfter('=')?.trim()?.removeSurrounding("\"")?.removeSurrounding("'").orEmpty()
require(tavilyKey.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "Invalid Tavily key format" }

// Memory sync config (public anon key; both optional). Empty → memory stays local-only; the build never fails on absence.
fun dotenvValue(name: String) = providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull
    ?.lineSequence()?.firstOrNull { it.trimStart().startsWith("$name=") }
    ?.substringAfter('=')?.trim()?.removeSurrounding("\"")?.removeSurrounding("'").orEmpty()
val supabaseUrl = dotenvValue("SUPABASE_URL").trimEnd('/')
val supabaseAnonKey = dotenvValue("SUPABASE_ANON_KEY")
require(supabaseUrl.isEmpty() || Regex("https://[A-Za-z0-9.-]+(:\\d+)?").matches(supabaseUrl)) { "Invalid Supabase URL format" }
require(supabaseAnonKey.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }) { "Invalid Supabase anon key format" }

val tesseractDependency = "cz.adaptech.tesseract4android:tesseract4android:4.9.0"
val tesseractAarForNative by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val tesseractNativeDirectory = layout.buildDirectory.dir("ocr-native")
val verifyTesseractAar by tasks.registering {
    inputs.files(tesseractAarForNative)
    doLast {
        val aar = inputs.files.singleFile
        val digest = MessageDigest.getInstance("SHA-256")
        aar.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(sha256 == "bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a") {
            "Unexpected Tesseract4Android 4.9.0 AAR SHA-256: $sha256"
        }
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        val libraries = listOf("libjpeg.so", "libpngx.so", "libleptonica.so", "libtesseract.so")
        ZipFile(aar).use { zip ->
            for (abi in abis) for (library in libraries) {
                check(zip.getEntry("jni/$abi/$library") != null) { "Missing OCR library: $abi/$library" }
            }
        }
    }
}
val extractTesseractNativeLibraries by tasks.registering(Sync::class) {
    dependsOn(verifyTesseractAar)
    from({ zipTree(tesseractAarForNative.singleFile) }) {
        include("jni/**/*.so")
        eachFile { path = path.removePrefix("jni/") }
        includeEmptyDirs = false
    }
    into(tesseractNativeDirectory)
}
tasks.configureEach {
    if (name.contains("NdkBuild", ignoreCase = true) || name.startsWith("externalNativeBuild")) {
        dependsOn(extractTesseractNativeLibraries)
    }
}

android {
    namespace = "com.galaxyrio.gracelauncher"
    compileSdk = 37
    buildToolsVersion = "36.1.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.galaxyrio.gracelauncher"
        minSdk = 28
        targetSdk = 37
        versionCode = 37
        versionName = "1.3.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TAVILY_API_KEY", "\"$tavilyKey\"")
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
        externalNativeBuild {
            ndkBuild {
                arguments += "TESSERACT_NATIVE_LIBS=${tesseractNativeDirectory.get().asFile.absolutePath}"
            }
        }
    }

    buildTypes {
        release {
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Map bundled fonts directly; variable weights share the same native
        // font buffer instead of inflating separate copies on the UI thread.
        noCompress += "ttf"
        noCompress += "traineddata"
    }
    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
        }
    }
    dependenciesInfo {
        // Disables dependency metadata when building APKs.
        includeInApk = false
        // Disables dependency metadata when building Android App Bundles.
        includeInBundle = false
    }
    lint {
        // Community translations can be incomplete; Android falls back to English.
        // Keep reporting missing strings without blocking release builds.
        warning += "MissingTranslation"
    }
    // These local tests fake Context/Bundle access, not Android framework behavior.
    testOptions { unitTests.isReturnDefaultValues = true }

    // grace-eval: task model, replay and trace code shared by the host (test) and device (androidTest) runners.
    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    implementation(tesseractDependency)
    add(tesseractAarForNative.name, "$tesseractDependency@aar") { isTransitive = false }
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.material.kolor)
    implementation(libs.aboutlibraries.core)
    implementation(libs.jsoup)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303") // JVM unit tests only: android.jar stubs org.json (returnDefaultValues), real parser needed for Wikipedia fixtures
    testImplementation("com.google.ai.edge.litertlm:litertlm-jvm:0.18.0") // host-side opt-in model runs; replaces litertlm-android on the unit-test classpath
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

aboutLibraries {
    offlineMode = true
    collect {
        includeTestVariants = false
        fetchRemoteLicense = false
        fetchRemoteFunding = false
    }
    export {
        excludeFields.add("License.content")
    }
}

// Unit tests run on the host JVM: swap the Android LiteRT-LM AAR for the JVM artifact (same API) at runtime.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.google.ai.edge.litertlm", module = "litertlm-android")
}
tasks.withType<Test>().configureEach {
    // Opt-in real-model runs; when a property is absent the opt-in classes Assume-skip.
    listOf("hostModelPath", "hostBackend", "harnessEval", "evalOut", "evalHarness", "evalTasks", "evalOverlay", "evalLiveBudget").forEach { k ->
        providers.gradleProperty(k).orNull?.let { systemProperty(k, it) }
    }
}
