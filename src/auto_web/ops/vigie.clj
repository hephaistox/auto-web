(ns auto-web.ops.vigie
  "Watching the vigie, the operator's own monitor that probes the site from outside (socle:REQ-EXP-010,
  socle:REQ-EXP-011).

  The vigie sends its heartbeat each minute: a `POST` carrying its token (`X-Vigie-Token`), with the state of
  its last round in the body. The site keeps the time and the body of the last one, and every minute
  (`check!`) looks at their age: past the silence allowed, the vigie no longer watches — its machine, its
  connection or the vigie itself is down — and the operator is alerted once, and once more when the
  heartbeat is back. The vigie only goes out: no port is open at its end.

  Only the token says a request is the vigie's — its User-Agent is copied by anyone. The vigie goes through
  its own rate limits (`auto-web.domain.vigie/vigie-rules`), and is counted apart."
  (:require
   [auto-core.schema      :as core-schema]
   [auto-web.domain.vigie :as vigie]
   [clojure.string        :as str])
  (:import (java.nio.charset StandardCharsets)
           (java.security MessageDigest)
           (java.time Instant ZoneId)
           (java.time.format DateTimeFormatter)))

(defn vigie-request?
  "Whether `req` carries `X-Vigie-Token` equal to `token`, compared in constant time. Without a token, no
  request is the vigie's."
  [req token]
  (let [given (get-in req [:headers "x-vigie-token"])]
    (boolean (and (not (str/blank? token))
                  given
                  (MessageDigest/isEqual (.getBytes ^String given StandardCharsets/UTF_8)
                                         (.getBytes ^String token StandardCharsets/UTF_8))))))

(defn heartbeat-handler
  "The vigie's heartbeat: `{:at :body}` kept in the atom `last-beat`, 204. Without the token, `on-invalid`
  `(fn [req])` (a security event) and the site's answer to an unknown address, `not-found` `(fn [req])`, in
  the visitor's language (socle:REQ-LAN-006); a bare 404 by default. `token` `(fn [])`, `clock` `(fn [])`. Checked
  here, once: an invalid one throws."
  [{:keys [token clock last-beat on-invalid not-found]
    :or {not-found (constantly {:status 404
                                :headers {}})}
    :as opts}]
  (core-schema/validated [:map
                          [:token ifn?]
                          [:clock ifn?]
                          [:last-beat [:fn #(instance? clojure.lang.IAtom %)]]
                          [:on-invalid {:optional true}
                           [:maybe ifn?]]
                          [:not-found {:optional true}
                           ifn?]]
                         opts
                         "Options of the heartbeat handler are invalid")
  (fn [req]
    (if (vigie-request? req (token))
      (do (reset! last-beat {:at (clock)
                             :body (vigie/one-line (some-> (:body req)
                                                           slurp))})
          {:status 204
           :headers {}})
      (do (when on-invalid (on-invalid req)) (not-found req)))))

(defn- time-text
  [ms zone]
  (.format (DateTimeFormatter/ofPattern "d/MM/yyyy HH:mm")
           (.atZone (Instant/ofEpochMilli ms) (ZoneId/of zone))))

(defn check!
  "Look at the age of the last heartbeat (atom `last-beat`) at `now`, update the atom `state`, and alert
  `(alert! subject text)` when the vigie falls silent or is heard again
  ([[auto-web.domain.vigie/look]]), its time in `:zone`, the operator's time zone. Returns the event, if any.

  Before any heartbeat, the silence counts from the first check, kept in `state` under `:since`: a vigie
  stopped before the site restarts is noticed too (REQ-VIG-006)."
  [now
   {:keys [last-beat state silence-ms alert! zone]
    :as opts}]
  (let [{:keys [at body]} @last-beat
        [st event] (vigie/look @state at silence-ms now)]
    (reset! state st)
    (when event
      (apply alert!
             (vigie/message event (when at (time-text at (or zone "Europe/Paris"))) body opts)))
    event))

(defn wrap-vigie-apart
  "The vigie's requests through `vigie-limits` (a middleware), marked `marker` true for what follows (the
  counts); every other request through `others-limits`."
  [handler
   {:keys [vigie? vigie-limits others-limits marker]
    :as opts}]
  (core-schema/validated
   [:map [:vigie? ifn?] [:vigie-limits ifn?] [:others-limits ifn?] [:marker :keyword]]
   opts
   "Options of wrap-vigie-apart are invalid")
  (let [others (others-limits handler)
        vigie (vigie-limits handler)]
    (fn [req] (if (vigie? req) (vigie (assoc req marker true)) (others req)))))
