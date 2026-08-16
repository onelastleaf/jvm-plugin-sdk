import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

plugins {
    base
    `maven-publish`
}

allprojects {
    group = "org.onelastleaf"
    version = "0.1.0"
}

subprojects {
    plugins.withId("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                pom {
                    name = "onelastleaf plugin SDK (${project.name})"
                    description = "JVM SDK for trusted onelastleaf process plugins"
                    url = "https://github.com/onelastleaf/jvm-plugin-sdk"
                    licenses {
                        license {
                            name = "GNU General Public License v3.0 only"
                            url = "https://www.gnu.org/licenses/gpl-3.0-standalone.html"
                            distribution = "repo"
                        }
                    }
                    developers {
                        developer {
                            id = "onelastleaf"
                            name = "onelastleaf contributors"
                        }
                    }
                    scm {
                        connection = "scm:git:https://github.com/onelastleaf/jvm-plugin-sdk.git"
                        developerConnection =
                            "scm:git:ssh://git@github.com/onelastleaf/jvm-plugin-sdk.git"
                        url = "https://github.com/onelastleaf/jvm-plugin-sdk"
                    }
                }
            }
        }
    }
}
