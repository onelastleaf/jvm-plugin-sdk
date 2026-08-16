plugins {
    kotlin("jvm") version "2.2.20"
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}
kotlin { jvmToolchain(21) }
java { withSourcesJar() }
tasks.test { useJUnitPlatform() }
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-kotlin"
            from(components["java"])
        }
    }
}
