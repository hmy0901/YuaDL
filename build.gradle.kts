plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("yuadl.liveTests", System.getProperty("yuadl.liveTests") ?: "false")
        systemProperty("yuadl.perfBench", System.getProperty("yuadl.perfBench") ?: "false")
        testLogging {
            showStandardStreams = System.getProperty("yuadl.liveTests") == "true" ||
                System.getProperty("yuadl.perfBench") == "true"
        }
    }
}
