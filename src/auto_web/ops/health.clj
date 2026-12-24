(ns auto-web.ops.health
  "A site's real health (socle:REQ-TST-007): `/health` says whether the services the site needs answer. Each
  service is `ok`, `failed`, or `not configured` (a test environment without a mail server); only `failed`
  makes the answer 503. Nothing else is told: no host, no error text.

  The application gives its services, `{name (fn [])}`, each returning one of the three states; `check` and
  `reachable` help write them."
  (:require
   [auto-core.log          :as core-log]
   [auto-core.schema       :as core-schema]
   [auto-web.domain.health :as health]
   [auto-web.middleware    :as middleware])
  (:import (java.net InetSocketAddress Socket)))

(defn check
  "`:ok` when `f` returns, `:failed` when it throws (logged, under `service`)."
  [service f]
  (try (f)
       :ok
       (catch Exception e
         ;; never its message, which may name a host or quote a value
         (core-log/warn (str "health: " service " failed: " (middleware/exception-trace e)))
         :failed)))

(defn reachable
  "Whether `host` accepts a connection on `port` within `timeout-ms`: a mail server, say. Sending a message
  would prove more, and fill a mailbox: connecting is enough to tell it is reachable."
  [service host port timeout-ms]
  (check service
         #(with-open [s (Socket.)]
            (.connect s (InetSocketAddress. ^String host (int port)) (int timeout-ms)))))

(defn handler
  "The `/health` handler of `services` `{name (fn [])}`, checked here, once: an invalid one throws."
  [services]
  (core-schema/validated [:map-of :keyword ifn?]
                         services
                         "Services of the health handler are invalid")
  (fn [_req]
    (let [{:keys [status services]} (health/report (into {} (for [[k f] services] [k (f)])))]
      {:status status
       :headers {"Content-Type" "application/json"
                 "Cache-Control" "no-store"}
       :body (health/body services)})))
