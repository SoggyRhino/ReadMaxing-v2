plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

group = "com.readmaxing"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":packages:epub"))
    implementation(libs.clikt)
    implementation(libs.gson)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.readmaxing.epub.cli.MainKt")
    applicationName = "epub-cli"
    applicationDefaultJvmArgs = listOf(
        "-Dfile.encoding=UTF-8",
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
        "-Dstdin.encoding=UTF-8",
    )
}

kotlin {
    jvmToolchain(17)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}
