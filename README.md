# onelastleaf JVM plugin SDK

Build an [onelastleaf](https://github.com/onelastleaf/onelastleaf) plugin in
Java, Kotlin, Scala, or Clojure without implementing the gRPC protocol
yourself.

There is only one runtime in this repository. The `java` module owns the
protobuf types, gRPC transport, handshake, job lifecycle, cancellation, host
calls, logging, and artifact transfer. The other three modules are small,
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

The generated dependency is resolved from Maven Central. If version `0.1.0`
has not been published yet, first publish this SDK checkout to your local Maven
repository as described below, then add `mavenLocal()` before `mavenCentral()`
in the generated `build.gradle.kts`:

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}
```

That local repository must be visible to the user account running the `oll`
daemon, because the daemon runs the source build recipe.

## Build and test the SDK

You need a Java 21 JDK and a recent Gradle on `PATH`. This repository does not
currently include a Gradle Wrapper, so the commands use your installed
`gradle` executable.

From the repository root, build every module and run the available unit tests:

```console
java -version
gradle --version
gradle clean build
```

During development, you can target one facade:

```console
gradle :java:test
gradle :kotlin:test
gradle :scala:test
gradle :clojure:build
```

The Clojure facade is a `.clj` resource, so its `build` task packages the module
but does not load the namespace or validate Clojure syntax. Use the `clj` smoke
check below, or the test in a generated Clojure project, for that. The Java,
Kotlin, and Scala modules have unit tests in their usual `src/test` trees.

The `conformance` module is an executable test plugin used by the shared oll
protocol suite. Building it checks that the executable can be packaged:

```console
gradle :conformance:installDist
```

Do not run that executable by itself and expect it to start a server. An oll
plugin is a client process; `oll` starts the loopback gRPC server and supplies
the endpoint when it launches the plugin.

To try this checkout from another project before a registry release, publish
all four artifacts to your local Maven repository:

```console
gradle publishToMavenLocal
```

## API at a glance

Each API builds the same kind of plugin: an immutable ID and version, followed
by one or more named actions. Calling `run()` connects to oll and blocks until
the plugin shuts down. These are plugin entry points for oll to launch, not
standalone commands for local testing; unit-test your action logic without
calling `run()`.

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

## Using Scala CLI and `clj`

The SDK build itself remains Gradle-based, but you can use your usual tools for
quick facade checks. Run `gradle publishToMavenLocal` first.

For Scala CLI, save this as `Smoke.scala`:

```scala
import org.onelastleaf.plugin.sdk.scala.Plugin

val plugin = Plugin("dev.example.scala-smoke", "0.1.0")
  .action("echo", "Echo values")((_, values) => values.mkString(" "))
```

Then compile it without starting a plugin process:

```console
scala-cli compile Smoke.scala \
  --scala 3.7.3 \
  --jvm system \
  --repository m2Local \
  --dependency org.onelastleaf:onelastleaf-plugin-sdk-scala:0.1.0
```

For Clojure CLI, a minimal `deps.edn` is:

```clojure
{:deps
 {org.onelastleaf/onelastleaf-plugin-sdk-clojure {:mvn/version "0.1.0"}}}
```

Now check that the facade loads and can construct a plugin builder:

```console
clj -M -e "(require '[onelastleaf.plugin-sdk :as oll]) (oll/plugin \"dev.example.clojure-smoke\" \"0.1.0\")"
```

These instructions deliberately use `clj`; a `/usr/bin/clojure` executable is
not required. The Clojure project generated by `oll plugin new` also does not
call a system `clojure` command: Gradle resolves the Clojure library and creates
a Java launcher in the installed plugin distribution.

## Connect the project to oll

The SDK handles the runtime protocol, while the generated `oll.toml` tells oll
how to build and launch your particular project. The normal source workflow is:

1. Generate a project and implement its actions.
2. Run `gradle test` in that project.
3. Commit the project, including `oll.toml`, and push it to a Git remote.
4. Ask oll to install that remote, then start the plugin.

For example:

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

## Common snags

- **The SDK artifact cannot be resolved:** use a published SDK version, or run
  `gradle publishToMavenLocal` and put `mavenLocal()` first in the consuming
  project. Check that oll's daemon user sees the same Maven local repository.
- **Clojure says `clojure` is missing:** use `clj` for Clojure CLI commands.
  Generated plugin builds and installed launchers do not require a
  `/usr/bin/clojure` binary.
- **The plugin asks for `OLL_PLUGIN_ENDPOINT`:** start it through
  `oll plugin start`, not with `java`, `scala-cli run`, or `clj -M` directly.
- **The handshake reports a protocol fingerprint mismatch:** the SDK and oll
  build describe different protocol versions. Use the SDK release matched to
  your oll release; the fingerprint check is intentionally exact.

## License

[GNU GPL v3.0 only](LICENSE)
