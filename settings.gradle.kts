plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "ReadMaxing"
include(":apps:android", ":packages:epub", ":tools:epub-cli")
