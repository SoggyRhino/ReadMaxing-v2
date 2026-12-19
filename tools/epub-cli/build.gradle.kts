plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

group = "com.readmaxing"
version = "0.1.0"

dependencies {
    implementation(project(":packages:epub"))
    implementation(libs.clikt)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.readmaxing.epub.cli.MainKt")
    applicationName = "epub-cli"
    applicationDefaultJvmArgs = listOf(
        "-Dfile.encoding=UTF-8",
    )
}

kotlin {
    jvmToolchain(17)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}
