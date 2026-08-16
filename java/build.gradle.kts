plugins {
    `java-library`
    `maven-publish`
    id("com.google.protobuf") version "0.9.5"
}

dependencies {
    api("com.google.protobuf:protobuf-java:4.32.1")
    api("io.grpc:grpc-api:1.75.0")
    implementation("io.grpc:grpc-netty-shaded:1.75.0")
    implementation("io.grpc:grpc-protobuf:1.75.0")
    implementation("io.grpc:grpc-stub:1.75.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

sourceSets.main {
    proto.srcDir("../proto")
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:4.32.1" }
    plugins {
        create("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:1.75.0" }
    }
    generateProtoTasks {
        all().configureEach { plugins { create("grpc") } }
    }
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) }; withSourcesJar() }
tasks.test { useJUnitPlatform() }

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "onelastleaf-plugin-sdk-java"
            from(components["java"])
        }
    }
}
