import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.external.javadoc.StandardJavadocDocletOptions

plugins {
    `java-library`
    `maven-publish`
    alias(libs.plugins.protobuf)
}

dependencies {
    api(libs.protobuf.java)
    api(libs.grpc.api)
    api(libs.grpc.stub)
    implementation(libs.grpc.netty)
    implementation(libs.grpc.protobuf)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

sourceSets.main {
    proto.srcDir("../proto")
}

val protobufVersion = libs.versions.protoc.get()
val grpcVersion = libs.versions.grpc.get()

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:$protobufVersion" }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:$grpcVersion"
        }
    }
    generateProtoTasks {
        all().configureEach { plugins { create("grpc") } }
    }
}

tasks.named<Javadoc>("javadoc") {
    description = "Generates strict documentation for the supported Java SDK API."
    source = sourceSets.main.get().allJava.matching {
        include("org/onelastleaf/plugin/sdk/**")
    }
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        charSet = "UTF-8"
        docEncoding = "UTF-8"
        addBooleanOption("Xdoclint:all", true)
        addBooleanOption("Werror", true)
        addBooleanOption("notimestamp", true)
        windowTitle = "onelastleaf JVM plugin SDK $project.version"
        docTitle = "onelastleaf JVM plugin SDK $project.version"
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-java"
            from(components["java"])
        }
    }
}
