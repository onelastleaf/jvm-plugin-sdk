# onelastleaf JVM plugin SDK

Build an [onelastleaf](https://github.com/onelastleaf/onelastleaf) plugin in
Java, Kotlin, Scala, or Clojure without implementing the gRPC protocol
yourself.

There is only one runtime in this repository. The `java` module owns the
protobuf types, gRPC transport, handshake, job lifecycle, cancellation, host
calls, logging, and artifact publication. The other three modules are small,
idiomatic facades over that core:

| Language | Maven artifact | What it contains |
| --- | --- | --- |
| Java | `org.onelastleaf:onelastleaf-plugin-sdk-java:0.1.0` | The complete runtime and Java API |
| Kotlin | `org.onelastleaf:onelastleaf-plugin-sdk-kotlin:0.1.0` | Kotlin DSL plus the Java runtime |
| Scala | `org.onelastleaf:onelastleaf-plugin-sdk-scala:0.1.0` | Scala 3 facade plus the Java runtime |
| Clojure | `org.onelastleaf:onelastleaf-plugin-sdk-clojure:0.1.0` | Clojure functions plus the Java runtime |

Choose the artifact for your language. You do not need to add the Java
artifact separately; each facade brings it in transitively.

## The shortest path to a plugin

If you want to write a plugin rather than work on the SDK itself, let `oll`
create the project. It writes a normal, independent Gradle project with an
example `echo` action, a test, and the `oll.toml` manifest used to build and run
the plugin. Generated JVM projects do not include a Gradle Wrapper: keep a
recent `gradle` and a Java 21 JDK on `PATH`, because oll uses that Gradle
installation when it builds the plugin from source.

```console
oll plugin new hello-jvm \
  --language kotlin \
  --id dev.example.hello-jvm \
  --name hello-jvm
cd hello-jvm
gradle test
```

Replace `kotlin` with `java`, `scala`, or `clojure` as needed. All four
generated projects use Gradle for reproducible packaging, even if you normally
use `scala-cli` or `clj` while developing.

The generated project downloads its language-specific SDK artifact from Maven
Central. If you are adding the SDK to an existing Gradle project instead, use
the same repository and choose one artifact from the table above:

```kotlin
repositories { mavenCentral() }

dependencies {
    implementation("org.onelastleaf:onelastleaf-plugin-sdk-kotlin:0.1.0")
}
```

Change `kotlin` in the artifact name to `java`, `scala`, or `clojure` for the
other APIs. The facade artifacts already depend on the Java runtime, so add
only one SDK dependency.

## Build and test the SDK

You need a Java 21 JDK. The repository includes a pinned Gradle Wrapper, so you
do not need a separate Gradle installation. The first build downloads Gradle,
the protobuf compiler, and Maven dependencies unless they are already cached.

Gradle supplies the Kotlin, Scala, and Clojure compilers used by this build, so
only the JDK is required. If those tools are already installed, these are handy
sanity checks for your local environment:

```console
kotlinc -version
scala-cli version
clj -Sdescribe
```

In particular, the Clojure module does not invoke `/usr/bin/clojure`. Gradle
loads Clojure from its Maven dependency, while any Clojure CLI work you do
outside Gradle can use `clj` normally.

From the repository root, build every module and run the available unit tests:

```console
java -version
./gradlew --version
./gradlew clean build
```

During development, you can target one facade:

```console
./gradlew :java:test
./gradlew :kotlin:test
./gradlew :scala:test
./gradlew :clojure:test
```

The Clojure facade is a `.clj` resource, but its JUnit smoke test loads the real
namespace through the Clojure runtime. Syntax and namespace regressions are
therefore caught in this repository as well as in generated plugin projects.

The `conformance` module is an executable test plugin used by the shared oll
protocol suite. Building it checks that the executable can be packaged:

```console
./gradlew :conformance:installDist
```

This packages the test plugin; the shared oll protocol suite is what launches
that executable and runs the full conformance checks. Do not run it by itself
and expect it to start a server. An oll plugin is a client process: `oll`
starts the loopback gRPC server and supplies the endpoint when it launches the
plugin.

To run that protocol suite, build the fixture above and then run the ignored
integration test from an onelastleaf checkout. Replace both example paths with
the paths on your machine:

```console
cd /path/to/onelastleaf
OLL_SDK_CONFORMANCE_PROGRAM=/path/to/jvm-plugin-sdk/conformance/build/install/conformance/bin/conformance \
  cargo test --test plugin_sdk_conformance \
  external_sdk_obeys_the_plugin_protocol -- --ignored --exact
```

## Publish a release

This section is for SDK maintainers. Releases use Gradle's existing Maven
publications, Gradle signing, and NMCP to upload one deployment to the Central
Publisher Portal. Uploads are user-managed: a successful Gradle invocation
validates the deployment but never releases it automatically.

For a local release, keep the Portal token in
`~/.gradle/gradle.properties`:

```properties
mavenCentralUsername=<Portal token username>
mavenCentralPassword=<Portal token password>
signing.gnupg.keyName=<signing key ID>
```

The local path signs through `gpg` and its agent, so leave the private key in
the GPG keyring and do not copy it or its passphrase into the project. If the
release later runs in GitHub Actions, store `mavenCentralUsername`,
`mavenCentralPassword`, `signingKey`, and `signingPassword` as repository or
environment secrets and expose them as `ORG_GRADLE_PROJECT_...` environment
variables. `signingKey` is the complete ASCII-armored private key; an optional
`signingKeyId` selects a signing subkey.

Build and inspect all four publications locally before uploading them:

```console
./gradlew clean check publishToMavenLocal
./gradlew publishAggregationToCentralPortal
```

After Central reports `VALIDATED`, inspect the deployment in the Portal and
publish or drop it there. Released Maven Central coordinates are immutable.

## API at a glance

Each API builds the same kind of plugin: an immutable ID and version, followed
by one or more named actions. `run()` connects to oll and returns a
`CompletionStage`; the examples join that stage so their main process stays
alive until shutdown. These are plugin entry points for oll to launch, not
standalone commands for local testing, so unit-test action logic without calling
`run()`.

### Java

```java
import java.util.concurrent.CompletableFuture;
import org.onelastleaf.plugin.sdk.ActionResult;
import org.onelastleaf.plugin.sdk.Plugin;

public final class PluginMain {
    public static void main(String[] args) {
        Plugin.builder("dev.example.hello-java", "0.1.0")
            .action("echo", "Return the supplied arguments", (context, values) ->
                CompletableFuture.completedFuture(
                    ActionResult.string(String.join(" ", values))))
            .build()
            .run()
            .toCompletableFuture()
            .join();
    }
}
```

### Kotlin

```kotlin
import org.onelastleaf.plugin.sdk.kotlin.action
import org.onelastleaf.plugin.sdk.kotlin.plugin
import org.onelastleaf.plugin.sdk.kotlin.stringResult

fun main() = plugin("dev.example.hello-kotlin", "0.1.0") {
    action("echo", "Return the supplied arguments") { _, values ->
        stringResult(values.joinToString(" "))
    }
}.run().toCompletableFuture().join()
```

### Scala 3

```scala
import org.onelastleaf.plugin.sdk.scala.Plugin

object PluginMain:
  def main(arguments: Array[String]): Unit =
    Plugin("dev.example.hello-scala", "0.1.0")
      .action("echo", "Return the supplied arguments")((_, values) =>
        values.mkString(" ")
      )
      .run()
      .toCompletableFuture
      .join()
```

### Clojure

```clojure
(ns example.plugin
  (:require [clojure.string :as string]
            [onelastleaf.plugin-sdk :as oll]))

(defn echo-action [_ values]
  (oll/string-result (string/join " " values)))

(defn -main [& _]
  (-> (oll/plugin "dev.example.hello-clojure" "0.1.0")
      (oll/action "echo" "Return the supplied arguments" echo-action)
      (oll/run)
      (.toCompletableFuture)
      (.join)))
```

Keep business logic such as `echo-action` separate from `run()` so it can be
tested without an oll process.

Handlers may be asynchronous. Java uses `CompletionStage` directly, Kotlin
provides `asyncAction`, and Scala provides `resultAction` and `asyncAction` for
handlers that need more than the string-returning `action` shortcut. A Clojure
handler may return either an `ActionResult` or a
`CompletionStage<ActionResult>`. The job-scoped `ActionContext` exposes
configuration/document host calls, structured logging, cooperative
cancellation, and file-backed artifact streaming. Once a job settles or
cancellation begins, the context rejects new output for that job.
Return a stage that represents all of the handler's asynchronous work; compose
host calls and artifact transfers instead of starting them and discarding their
stages.

## Connect the project to oll

The SDK handles the runtime protocol, while the generated `oll.toml` tells oll
how to build and launch your particular project. The normal source workflow is:

1. Generate a project and implement its actions.
2. Run `gradle test` in that project.
3. Commit the project, including `oll.toml`, and push it to a Git remote.
4. Ask oll to install that remote, then start the plugin.

Plugin commands talk to a running user-level oll daemon. If this machine does
not have a deployment yet, initialize it once; otherwise skip the first command:

```console
oll init workstation
oll start
oll status
```

You can use `oll run` in a foreground terminal instead of `oll start` while
developing. With oll running, install and exercise the plugin:

```console
oll plugin install https://github.com/example/hello-jvm.git --source
oll plugin start dev.example.hello-jvm
oll plugin info dev.example.hello-jvm

oll plugin call dev.example.hello-jvm echo -- hello from the JVM
# The call prints a JobId. Inspect the result with:
oll job info <job-id>

oll plugin log dev.example.hello-jvm
oll plugin stop dev.example.hello-jvm
```

A newly installed plugin starts in the stopped state. `plugin start` records
the desired running state; `plugin call` does not start it implicitly.

You should not set `OLL_PLUGIN_ENDPOINT` in the project manifest or make the
plugin listen on a port. At runtime, oll:

- opens a private loopback gRPC server on an ephemeral port;
- starts the installed plugin and sets `OLL_PLUGIN_ENDPOINT`;
- reserves the plugin's stdin as a parent-liveness pipe;
- records the plugin's stdout and stderr in its per-plugin log.

The SDK reads that endpoint, connects as the gRPC client, completes the
handshake, and exits when stdin reaches EOF or oll requests shutdown. Running a
plugin main class directly therefore fails with `OLL_PLUGIN_ENDPOINT is
required`; that is the expected guardrail, not a missing configuration file.

`oll plugin log` shows output from a running plugin. If the Gradle source build
fails during install, use the retained build-log path reported by the install
diagnostic instead; build output is not written to `plugin.log`.

## Protocol evolution

This SDK follows the canonical protobuf wire contract. It never computes,
embeds, publishes, or compares a schema hash or fingerprint. Descriptor-wide
hashes change for compatible additions and unrelated services, so they reject
valid peers. Protocol changes instead preserve field numbers and wire types,
give additions safe absent semantics, and tolerate unknown fields. Exact SDK
pins provide reproducible builds; they are not protobuf API versioning.

The plugin protocol also has no fixed encoded-envelope size limit. The Java
transport uses gRPC's largest supported inbound setting instead of retaining its
small default. Artifact bytes still use the bounded chunk size negotiated in
`HostHello` and are streamed from a `Path` rather than buffered as one message.

## When something goes wrong

- **The SDK artifact cannot be resolved:** confirm that the requested version
  exists on Maven Central and that the project declares `mavenCentral()`.
  Gradle's `--info` output can help diagnose repository, proxy, or credential
  problems.
- **Installation fails while Gradle is running:** read the build-log path in the
  install diagnostic. `oll plugin log` contains runtime output, not source-build
  output.
- **Clojure says `clojure` is missing:** use `clj` for Clojure CLI commands.
  Generated plugin builds and installed launchers do not require a
  `/usr/bin/clojure` binary.
- **The plugin asks for `OLL_PLUGIN_ENDPOINT`:** start it through
  `oll plugin start`, not with `java`, `scala-cli run`, or `clj -M` directly.

## License

[GNU GPL v3.0 or later](LICENSE)
