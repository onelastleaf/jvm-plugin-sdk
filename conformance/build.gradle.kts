plugins {
    application
}

dependencies {
    implementation(project(":java"))
}

application { mainClass = "org.onelastleaf.plugin.sdk.conformance.Main" }
