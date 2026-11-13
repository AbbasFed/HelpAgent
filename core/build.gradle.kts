plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Desktop entry point for the evaluation suite (M5):
//   gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"
application {
    mainClass.set("edu.aub.helpagent.core.eval.ScenarioMain")
}

tasks.test {
    useJUnit()
    testLogging { events("failed", "skipped") ; showStandardStreams = false }
}
