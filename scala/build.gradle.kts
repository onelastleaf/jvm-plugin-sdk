plugins {
    scala
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    implementation("org.scala-lang:scala3-library_3:3.7.3")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}
java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
    withSourcesJar()
}
tasks.withType<ScalaCompile>().configureEach { scalaCompileOptions.additionalParameters = listOf("-release", "21") }
tasks.test { useJUnitPlatform() }
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-scala"
            from(components["java"])
        }
    }
}
