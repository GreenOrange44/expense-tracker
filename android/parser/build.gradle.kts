import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// A plain Kotlin/JVM module: no Android plugin, so any Android import fails to compile.
// That's the point (architecture A2): parsers stay pure and their tests run in milliseconds.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
}
