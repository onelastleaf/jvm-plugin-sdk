pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }

rootProject.name = "onelastleaf-plugin-sdk"
include("java", "kotlin", "scala", "clojure", "conformance")
