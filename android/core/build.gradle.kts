import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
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
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("vectors", project.file("../../protocol/test-vectors.json").absolutePath)
    // Broker URLs for MqttIntegrationTest; part of the inputs so a change re-runs the tests.
    val brokerUrls = System.getenv("CW_MQTT_TEST_URLS") ?: ""
    inputs.property("mqttTestUrls", brokerUrls)
    environment("CW_MQTT_TEST_URLS", brokerUrls)
    val retainedBestEffort = System.getenv("CW_MQTT_RETAINED_BEST_EFFORT") ?: ""
    inputs.property("mqttRetainedBestEffort", retainedBestEffort)
    environment("CW_MQTT_RETAINED_BEST_EFFORT", retainedBestEffort)
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
