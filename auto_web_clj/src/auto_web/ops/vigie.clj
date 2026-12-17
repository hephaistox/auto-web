(ns auto-web.ops.vigie
  "Watching the vigie, the operator's own monitor that probes the site from outside (socle:REQ-EXP-010,
  socle:REQ-EXP-011).

  The vigie sends its heartbeat each minute: a `POST` carrying its token (`X-Vigie-Token`), with the state of
  its last round in the body. The site keeps the time and the body of the last one, and every minute
  (`check!`) looks at their age: past the silence allowed, the vigie no longer watches — its machine, its
  connection or the vigie itself is down — and the operator is alerted once, and once more when the
  heartbeat is back. The vigie only goes out: no port is open at its end.

  Only the token says a request is the vigie's — its User-Agent is copied by anyone. The vigie goes through
  its own rate limits (`vigie-rules`), and is counted apart."
  (:require
   [clojure.string :as str])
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

(def max-body-chars "The body of a heartbeat is one short line: beyond, it is cut." 200)

(defn one-line
  [v]
  (let [s (str/trim (str/replace (str v) #"\s+" " "))] (subs s 0 (min max-body-chars (count s)))))

(defn heartbeat-handler
  "The vigie's heartbeat: `{:at :body}` kept in the atom `last-beat`, 204. Without the token, `on-invalid`
  `(fn [req])` (a security event) and the site's answer to an unknown address, `not-found` `(fn [req])`, in
  the visitor's language (socle:REQ-LAN-006); a bare 404 by default. `token` `(fn [])`, `clock` `(fn [])`."
  [{:keys [token clock last-beat on-invalid not-found]
    :or {not-found (constantly {:status 404
                                :headers {}})}}]
  (fn [req]
    (if (vigie-request? req (token))
      (do (reset! last-beat {:at (clock)
                             :body (one-line (some-> (:body req)
                                                     slurp))})
          {:status 204
           :headers {}})
      (do (when on-invalid (on-invalid req)) (not-found req)))))

(defn step
  "The new state (`{:alerted bool}`) once the vigie is found `silent?` or not, and the alert to send, if any:
  `:down` once when it falls silent, `:up` once when it is heard again. Pure."
  [{:keys [alerted]} silent?]
  (cond
    (and silent? (not alerted)) [{:alerted true} :down]
    (and (not silent?) alerted) [{:alerted false} :up]
    :else [{:alerted alerted} nil]))

(defn- time-text
  [ms zone]
  (.format (DateTimeFormatter/ofPattern "d/MM/yyyy HH:mm")
           (.atZone (Instant/ofEpochMilli ms) (ZoneId/of zone))))

(defn message
  "Subject and text of the alert `event`, from the last heartbeat `{:at :body}`; `opts` `:silence-ms`,
  `:zone` (the operator's time zone), `:signature`."
  [event {:keys [at body]} {:keys [silence-ms zone signature]}]
  (let [zone (or zone "Europe/Paris")]
    (case event
      :down
      ["La vigie ne donne plus de nouvelles"
       (str "Le site n'a reçu aucun pouls de la vigie depuis plus de "
            (quot silence-ms 60000)
            " minutes (dernier : "
            (if at (time-text at zone) "aucun")
            (when-not (str/blank? body) (str ", « " body " »"))
            ") : son ordinateur, sa connexion ou la vigie elle-même est arrêté. Le site n'est plus"
            " surveillé de l'extérieur.\n\n-- "
            signature
            "\n")]
      :up ["La vigie donne de nouveau des nouvelles"
           (str "Pouls reçu le "
                (time-text at zone)
                (when-not (str/blank? body) (str " : « " body " »"))
                ". La vigie surveille de nouveau le site.\n\n-- "
                signature
                "\n")])))

(defn check!
  "Look at the age of the last heartbeat (atom `last-beat`) at `now`, update the atom `state`, and alert
  `(alert! subject text)` when the vigie falls silent or is heard again. Returns the event, if any.

  Before any heartbeat, the silence counts from the first check, kept in `state` under `:since`: a vigie
  stopped before the site restarts is noticed too (REQ-VIG-006)."
  [now
   {:keys [last-beat state silence-ms alert!]
    :as opts}]
  (let [beat @last-beat
        since (or (:at beat) (:since @state) now)
        silent? (< silence-ms (- now since))
        [st event] (step @state silent?)]
    (reset! state (cond-> st
                    (nil? (:at beat)) (assoc :since since)))
    (when event (apply alert! (message event beat opts)))
    event))

(def vigie-rules
  "The vigie's own rate limits (`auto-web.middleware.rate-limits`), in place of the others: it sends about 30
  requests a minute, every minute. Far above that, yet a bound: a vigie gone wild must not flood the site."
  [{:name :vigie-minute
    :window-ms (* 60 1000)
    :max 200}
   {:name :vigie-hour
    :window-ms (* 60 60 1000)
    :max 6000}])

(defn wrap-vigie-apart
  "The vigie's requests through `vigie-limits` (a middleware), marked `marker` true for what follows (the
  counts); every other request through `others-limits`."
  [handler {:keys [vigie? vigie-limits others-limits marker]}]
  (let [others (others-limits handler)
        vigie (vigie-limits handler)]
    (fn [req] (if (vigie? req) (vigie (assoc req marker true)) (others req)))))
