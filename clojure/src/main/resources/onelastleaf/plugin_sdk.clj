(ns onelastleaf.plugin-sdk
  (:import [java.util.concurrent CompletableFuture CompletionStage]
           [java.util.function BiFunction]
           [org.onelastleaf.plugin.sdk ActionResult Plugin]))

(defn plugin
  "Creates the shared Java plugin builder."
  [id version]
  (Plugin/builder id version))

(defn action
  "Registers a handler returning either ActionResult or CompletionStage<ActionResult>."
  [builder name description handler]
  (.action builder name description
           (reify BiFunction
             (apply [_ context arguments]
               (let [result (handler context (vec arguments))]
                 (if (instance? CompletionStage result)
                   result
                   (CompletableFuture/completedFuture result))))))
  builder)

(defn string-result
  "Creates a string-valued action result."
  [value]
  (ActionResult/string value))

(defn run
  "Builds and starts the plugin, returning its CompletionStage."
  [builder]
  (.run (.build builder)))
