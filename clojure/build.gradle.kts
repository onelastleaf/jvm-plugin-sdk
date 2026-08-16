plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    api("org.clojure:clojure:1.12.3")
}
java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
    withSourcesJar()
}
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-clojure"
            from(components["java"])
        }
    }
}
