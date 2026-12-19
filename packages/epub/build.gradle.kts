plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

group = "com.readmaxing"
version = "0.1.0"

dependencies {
    implementation(libs.jsoup)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

kotlin {
    jvmToolchain(17)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}
