plugins {
    application
}

dependencies {
    implementation(project(":java"))
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
application { mainClass = "org.onelastleaf.plugin.sdk.conformance.Main" }
