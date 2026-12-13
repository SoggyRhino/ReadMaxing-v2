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
    implementation(project(":packages:epub-parser"))
    implementation(libs.clikt)
    implementation(libs.gson)
}

application {
    mainClass.set("com.readmaxing.epub.cli.MainKt")
    applicationName = "epub-cli"
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8")
}

kotlin {
    jvmToolchain(17)
}
