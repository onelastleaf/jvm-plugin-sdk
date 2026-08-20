plugins {
    scala
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":java"))
    api(libs.scala.library)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
tasks.withType<ScalaCompile>().configureEach { scalaCompileOptions.additionalParameters = listOf("-release", "21") }
publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-scala"
            from(components["java"])
        }
    }
}
