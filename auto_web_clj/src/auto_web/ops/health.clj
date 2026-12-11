(ns auto-web.ops.health
  "A site's real health (socle REQ-TST-007): `/health` says whether the services the site needs answer. Each
  service is `ok`, `failed`, or `not configured` (a test environment without a mail server); only `failed`
  makes the answer 503. Nothing else is told: no host, no error text.

  The application gives its services, `{name (fn [])}`, each returning one of the three states; `check` and
  `reachable` help write them."
  (:require
   [auto-core.log  :as core-log]
   [clojure.string :as str])
  (:import (java.net InetSocketAddress Socket)))

(defn check
  "`:ok` when `f` returns, `:failed` when it throws (logged, under `service`)."
  [service f]
  (try (f)
       :ok
       (catch Exception e
         ;; the kind of failure only: its message may name a host or quote a value
         (core-log/warn (str "health: " service " failed: " (.getName (class e))))
         :failed)))

(defn reachable
  "Whether `host` accepts a connection on `port` within `timeout-ms`: a mail server, say. Sending a message
  would prove more, and fill a mailbox: connecting is enough to tell it is reachable."
  [service host port timeout-ms]
  (check service
         #(with-open [s (Socket.)]
            (.connect s (InetSocketAddress. ^String host (int port)) (int timeout-ms)))))

(defn report
  "`{:status 200|503 :services {…}}` for the services' states."
  [services]
  {:status (if (some #{:failed} (vals services)) 503 200)
   :services services})

(defn handler
  "The `/health` handler of `services` `{name (fn [])}`."
  [services]
  (fn [_req]
    (let [{:keys [status services]} (report (into {} (for [[k f] services] [k (f)])))]
      {:status status
       :headers {"Content-Type" "application/json"
                 "Cache-Control" "no-store"}
       :body (str "{"
                  (str/join ","
                            (map (fn [[k v]]
                                   (format "\"%s\":\"%s\"" (name k) (str/replace (name v) "-" " ")))
                                 (sort services)))
                  "}")})))
