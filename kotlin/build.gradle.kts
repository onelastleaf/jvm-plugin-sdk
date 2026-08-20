plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    testImplementation(kotlin("test"))
    testRuntimeOnly(libs.junit.platform.launcher)
}
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-kotlin"
            from(components["java"])
        }
    }
}
