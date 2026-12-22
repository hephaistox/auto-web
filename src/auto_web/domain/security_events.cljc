(ns auto-web.domain.security-events
  "How the security events of a site are counted, when they call for an alert and what it says (socle:REQ-JRN-011,
  socle:REQ-JRN-013): pure functions, the same on every platform. `auto-web.ops.security-events` logs the events of a
  server.

  The thresholds are `{kind {:max n :window-ms m}}`."
  (:require
   [clojure.string :as str]))

(def default-alert-every-ms
  "At most one alert of a kind in this time: an attack lasting an hour sends one alert, not hundreds."
  (* 60 60 1000))

(def default-window-ms
  "The window of a kind of event that has no threshold: it is logged and counted, never alerted on."
  (* 60 60 1000))

(defn record
  "`st` with an event of `kind` at `now`, from the hashed `source`, about `detail` (the rule) on `entry` (the
  entry point): events older than the kind's window are dropped. Kept in memory only, for the alert to tell
  which rule or entry point is aimed at and whether one source or many. Pure."
  ([thresholds st kind now] (record thresholds st kind now nil nil nil))
  ([thresholds st kind now source detail] (record thresholds st kind now source detail nil))
  ([thresholds st kind now source detail entry]
   (let [window-ms (or (:window-ms (thresholds kind)) default-window-ms)]
     (update-in st
                [:events kind]
                (fn [es]
                  (conj (into [] (filter #(< (- now (:t %)) window-ms)) es)
                        {:t now
                         :source source
                         :detail detail
                         :entry entry}))))))

(defn alert?
  "Whether `st` calls for an alert of `kind` at `now`: past the threshold, and none sent within
  `alert-every-ms`. A kind without threshold is never alerted on."
  [thresholds alert-every-ms st kind now]
  (let [{:keys [max]} (thresholds kind)
        last-alert (get-in st [:alerted kind])]
    (and max
         (< max (count (get-in st [:events kind])))
         (or (nil? last-alert) (<= alert-every-ms (- now last-alert))))))

(defn message
  "The alert's text for `events` of `kind`: the rule of the alert and the count measured, the events by rule
  or entry point, and how concentrated their sources are — counted from the hashes, never naming a source
  (socle:REQ-JRN-013, socle:REQ-SEC-019)."
  [thresholds kind events]
  (let [{:keys [max window-ms]} (thresholds kind)
        n (count events)
        by-detail (->> events
                       (map #(or (:detail %) (:entry %) "(sans précision)"))
                       frequencies
                       (sort-by (comp - val)))
        by-source (sort-by - (vals (frequencies (map :source events))))
        top (or (first by-source) 0)
        others (rest by-source)]
    (str
     n
     " événements de sécurité « "
     (name kind)
     " » en "
     (quot window-ms 60000)
     " minutes (seuil : "
     max
     ").\n\nPar règle ou point d'entrée :\n"
     (apply str (for [[d c] (take 10 by-detail)] (str "  - " d " : " c "\n")))
     (when (< 10 (count by-detail)) (str "  - … et " (- (count by-detail) 10) " autres\n"))
     "\nSources : "
     (if (= 1 (count by-source))
       "toutes d'une même source."
       (str top
            " des "
            n
            " d'une même source ; les "
            (reduce + others)
            " autres réparties sur "
            (count others)
            " source(s)."))
     "\n\nAucune source n'est nommée : elles ne sont comptées que par empreinte, oubliée au redémarrage.\n")))

(defn one-line
  "`v` on one line, cut to 200 characters: what a log line may carry of a request."
  [v]
  (let [s (str/replace (str v) #"[\r\n\t]+" " ")] (subs s 0 (min 200 (count s)))))

(def default-refusals
  "The refusals `auto-web.ops.security-events/wrap-security-events` records, by status: an oversized request."
  {413 :oversized-request
   431 :oversized-request})

(def generic-refusals
  "The generic refusals a site records too, with [[default-refusals]], when nothing else does (
  socle:REQ-SEC-013): a request rejected, an authentication failed, an access refused."
  {400 :rejected-request
   401 :authentication-failure
   403 :access-refused})

(def thresholds-schema
  "The thresholds a tracker accepts."
  [:map-of :keyword [:map [:max nat-int?] [:window-ms pos-int?]]])
