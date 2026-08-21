import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.plugins.signing.SigningExtension

plugins {
    base
    `maven-publish`
}

allprojects {
    group = "org.onelastleaf"
    version = "0.1.0"
}

subprojects {
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain { languageVersion = JavaLanguageVersion.of(21) }
        }
        tasks.withType<JavaCompile>().configureEach {
            options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
        }
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
    plugins.withId("maven-publish") {
        pluginManager.apply("signing")
        extensions.configure<JavaPluginExtension> {
            withSourcesJar()
            withJavadocJar()
        }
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
        extensions.configure<SigningExtension> {
            val signingKey = providers.gradleProperty("signingKey").orNull
            if (signingKey == null) {
                useGpgCmd()
            } else {
                val signingPassword = providers.gradleProperty("signingPassword").orNull
                val signingKeyId = providers.gradleProperty("signingKeyId").orNull
                if (signingKeyId == null) {
                    useInMemoryPgpKeys(signingKey, signingPassword)
                } else {
                    useInMemoryPgpKeys(signingKeyId, signingKey, signingPassword)
                }
            }
            sign(extensions.getByType<PublishingExtension>().publications)
        }
    }
}
