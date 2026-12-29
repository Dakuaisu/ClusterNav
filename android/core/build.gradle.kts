import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    val repoRoot = rootProject.projectDir.parentFile
    systemProperty(
        "rideCoreResourcesDir",
        repoRoot.resolve("Packages/RideCore/Tests/RideCoreTests/Resources").absolutePath
    )
    systemProperty(
        "relayVectorsDir",
        repoRoot.resolve("relay/test/vectors").absolutePath
    )
    systemProperty(
        "hudVectorsDir",
        repoRoot.resolve("hud/vectors").absolutePath
    )
}
