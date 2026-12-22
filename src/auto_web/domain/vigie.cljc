(ns auto-web.domain.vigie
  "When the vigie, the operator's own monitor, is silent or heard again, and what the operator is told
  (socle:REQ-EXP-010): the same on every platform. `auto-web.ops.vigie` receives its heartbeats."
  (:require
   [clojure.string :as str]))

(def max-body-chars "The body of a heartbeat is one short line: beyond, it is cut." 200)

(defn one-line
  [v]
  (let [s (str/trim (str/replace (str v) #"\s+" " "))] (subs s 0 (min max-body-chars (count s)))))

(defn step
  "The new state (`{:alerted bool}`) once the vigie is found `silent?` or not, and the alert to send, if any:
  `:down` once when it falls silent, `:up` once when it is heard again. Pure."
  [{:keys [alerted]} silent?]
  (cond
    (and silent? (not alerted)) [{:alerted true} :down]
    (and (not silent?) alerted) [{:alerted false} :up]
    :else [{:alerted alerted} nil]))

(defn message
  "Subject and text of the alert `event`, from the last heartbeat, `at-text` its time as the operator
  reads it (nil when none came) and its `body`; `opts` `:silence-ms`, `:signature`."
  [event at-text body {:keys [silence-ms signature]}]
  (case event
    :down ["La vigie ne donne plus de nouvelles"
           (str
            "Le site n'a reçu aucun pouls de la vigie depuis plus de "
            (quot silence-ms 60000)
            " minutes (dernier : "
            (or at-text "aucun")
            (when-not (str/blank? body) (str ", « " body " »"))
            ") : son ordinateur, sa connexion ou la vigie elle-même est arrêté. Le site n'est plus"
            " surveillé de l'extérieur.\n\n-- "
            signature
            "\n")]
    :up ["La vigie donne de nouveau des nouvelles"
         (str "Pouls reçu le "
              at-text
              (when-not (str/blank? body) (str " : « " body " »"))
              ". La vigie surveille de nouveau le site.\n\n-- "
              signature
              "\n")]))

(def vigie-rules
  "The vigie's own rate limits (`auto-web.domain.limits`), in place of the others: it sends about 30
  requests a minute, every minute. Far above that, yet a bound: a vigie gone wild must not flood the site."
  [{:name :vigie-minute
    :window-ms (* 60 1000)
    :max 200}
   {:name :vigie-hour
    :window-ms (* 60 60 1000)
    :max 6000}])

(defn look
  "The new state and the event, `:down`, `:up` or nil, once the vigie is looked at, at `now`: `last-at`, the time of
  its last heartbeat (nil when none came), `silence-ms` the silence allowed. Before any heartbeat, the silence counts
  from the first look, kept under `:since`: a vigie stopped before the site restarts is noticed too. Pure."
  [state last-at silence-ms now]
  (let [since (or last-at (:since state) now)
        [st event] (step state (< silence-ms (- now since)))]
    [(cond-> st
       (nil? last-at) (assoc :since since))
     event]))
