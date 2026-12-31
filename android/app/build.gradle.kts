import java.io.File
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.Optional
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

abstract class SyncAssetsDirTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    @get:Optional
    abstract val subDir: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val root = outputDir.get().asFile
        if (root.exists()) root.deleteRecursively()
        val dest = subDir.orNull?.takeIf { it.isNotEmpty() }?.let { File(root, it) } ?: root
        dest.mkdirs()
        sources.files.forEach { src ->
            if (src.isDirectory) {
                src.copyRecursively(dest, overwrite = true)
            } else if (src.isFile) {
                val target = File(dest, src.name)
                if (src.name == "OFFLINE_NOTICES.md") {
                    val rewritten = src.readText(Charsets.UTF_8)
                        .replace("MapLibre Native for iOS 7.1.0", "MapLibre Native Android 13.9.0")
                        .replace("MapLibre Native iOS", "MapLibre Native Android")
                    target.writeText(rewritten, Charsets.UTF_8)
                } else {
                    src.copyTo(target, overwrite = true)
                }
            }
        }
    }
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

val relayHost = (localProps.getProperty("relayHost") ?: "")
    .trim()
    .removePrefix("https://")
    .removePrefix("http://")
    .trimEnd('/')

val packCatalogueUrl = (localProps.getProperty("packCatalogueUrl")
    ?: "https://dakuaisu.github.io/clusternav-maps/v1/catalog.json").trim()

val weatherHost = (localProps.getProperty("weatherHost") ?: "api.open-meteo.com")
    .trim()
    .removePrefix("https://")
    .removePrefix("http://")
    .trimEnd('/')

val watchCompanionEnabled = (
    providers.gradleProperty("watchCompanion").orNull
        ?: localProps.getProperty("watchCompanion")
        ?: "false"
    ).trim().equals("true", ignoreCase = true)

val requestedDebugAbis: List<String>? = when (
    val raw = providers.gradleProperty("abi").orNull?.trim()
) {
    null, "" -> listOf("arm64-v8a")
    "all" -> null
    else -> raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null }
}

val repoRoot = rootProject.projectDir.parentFile

val syncMapAssets = tasks.register<SyncAssetsDirTask>("syncMapAssets") {
    sources.from(repoRoot.resolve("MapAssets"))
    subDir.set("MapAssets")
}

val syncNoticeAssets = tasks.register<SyncAssetsDirTask>("syncNoticeAssets") {
    sources.from(
        repoRoot.resolve("LICENSE.md"),
        repoRoot.resolve("THIRD_PARTY_NOTICES.md"),
        repoRoot.resolve("OFFLINE_NOTICES.md")
    )
    subDir.set("notices")
}

android {
    namespace = "com.clusternav.android"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.clusternav.android"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "RELAY_HOST", "\"${relayHost.replace("\"", "\\\"")}\"")
        buildConfigField("String", "PACK_CATALOGUE_URL", "\"${packCatalogueUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "WEATHER_HOST", "\"${weatherHost.replace("\"", "\\\"")}\"")
        buildConfigField("boolean", "WATCH_COMPANION_ENABLED", watchCompanionEnabled.toString())
        buildConfigField("String", "VALHALLA_VERSION", "\"valhalla-3.9.2\"")
        manifestPlaceholders["relayHost"] = relayHost.ifEmpty { "relay.disabled.invalid" }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        debug {
            if (requestedDebugAbis != null) {
                ndk {
                    abiFilters.clear()
                    abiFilters.addAll(requestedDebugAbis)
                }
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add(if (watchCompanionEnabled) "src/watchCompanion/kotlin" else "src/noWatch/kotlin")
            if (watchCompanionEnabled) {
                res.directories.add("src/watchCompanion/res")
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(syncMapAssets, SyncAssetsDirTask::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(syncNoticeAssets, SyncAssetsDirTask::outputDir)
        if (watchCompanionEnabled) {
            variant.sources.manifests.addStaticManifestFile("src/watchCompanion/AndroidManifest.xml")
        }
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.sqlite.bundled)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.projected)
    if (watchCompanionEnabled) {
        implementation(libs.play.services.wearable)
    }

    implementation(libs.okhttp)
    implementation(libs.maplibre)
    implementation(libs.valhalla.mobile)
    implementation(libs.zxing.core)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.sqlite.bundled.jvm)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.car.app.testing)
}
