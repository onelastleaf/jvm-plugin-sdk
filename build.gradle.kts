import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.GenerateMavenPom
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.plugins.signing.SigningExtension
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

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
                            name = "GNU General Public License v3.0 or later"
                            url = "https://spdx.org/licenses/GPL-3.0-or-later.html"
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

val pomGenerators = subprojects.map { it.tasks.withType<GenerateMavenPom>() }
val verifyPomLicenseMetadata by tasks.registering {
    group = "verification"
    description = "Verifies that published POMs declare GPL-3.0-or-later."
    pomGenerators.forEach { dependsOn(it) }

    doLast {
        val expectedFields = mapOf(
            "name" to "GNU General Public License v3.0 or later",
            "url" to "https://spdx.org/licenses/GPL-3.0-or-later.html",
        )
        pomGenerators.flatMap { it.toList() }.forEach { generator ->
            val document = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(generator.destination)
            val licenses = document.getElementsByTagName("license")
            check(licenses.length == 1) {
                "${generator.path} generated ${licenses.length} license entries; expected one"
            }
            val license = licenses.item(0) as Element
            expectedFields.forEach { (elementName, expectedValue) ->
                val actualValue = license.getElementsByTagName(elementName)
                    .item(0)
                    ?.textContent
                    ?.trim()
                check(actualValue == expectedValue) {
                    "${generator.path} generated license $elementName '$actualValue'; " +
                        "expected '$expectedValue'"
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifyPomLicenseMetadata)
}
