(ns auto-web.domain.health
  "What a site tells of its health (socle:REQ-TST-007) from the state of its services, the same on every platform.
  `auto-web.ops.health` checks the services."
  (:require
   [clojure.string :as str]))

(defn report
  "`{:status 200|503 :services {…}}` for the services' states."
  [services]
  {:status (if (some #{:failed} (vals services)) 503 200)
   :services services})

(defn body
  "The states of `services` as JSON, in the order of their names: `{\"smtp\":\"not configured\"}`."
  [services]
  (str "{"
       (str/join ","
                 (map (fn [[k v]] (str "\"" (name k) "\":\"" (str/replace (name v) "-" " ") "\""))
                      (sort-by key services)))
       "}"))
