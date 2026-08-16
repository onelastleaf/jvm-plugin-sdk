(ns onelastleaf.plugin-sdk
  (:import [java.util.concurrent CompletableFuture]
           [java.util.function BiFunction]
           [org.onelastleaf.plugin.sdk ActionResult Plugin]))

(defn plugin [id version]
  (Plugin/builder id version))

(defn action [builder name description handler]
  (.action builder name description
           (reify BiFunction
             (apply [_ context arguments]
               (CompletableFuture/completedFuture
                (handler context (vec arguments))))))
  builder)

(defn string-result [value]
  (ActionResult/string value))

(defn run [builder]
  (.run (.build builder)))
