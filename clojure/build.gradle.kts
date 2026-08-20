plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    api(libs.clojure)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-clojure"
            from(components["java"])
        }
    }
}
