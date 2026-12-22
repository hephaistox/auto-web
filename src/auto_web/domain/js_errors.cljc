(ns auto-web.domain.js-errors
  "Which JavaScript errors the operator is told of (socle:REQ-JRW-005), and how: pure functions over the errors already
  seen, the same on every platform. `auto-web.ops.js-errors` keeps them for a server and sends the alerts."
  (:require
   [auto-web.domain.counts :as counts]
   [clojure.string         :as str]))

(def window-ms
  "The span of the « many errors » count, and of the cap of « new error » alerts, by default."
  (* 60 60 1000))

(def max-new-per-hour
  "« New error » alerts in a window at most, by default: a flood of distinct messages (a broken release, someone posting
  to the entry point) is told by the « many errors » alert, not by hundreds."
  10)

(def fresh
  "`:seen` #{[day error]} told or found already counted, today only; `:times` of the errors of the last hour;
  `:new-times` of the « new error » alerts of the last hour; `:alerted` of the last « many errors » one."
  {:seen #{}
   :times []
   :new-times []
   :alerted nil})

(defn seen?
  "Whether `error` at `now` was already seen today in `st`."
  [st error now]
  (contains? (:seen st) [(counts/day now) error]))

(defn step
  "The new state once `error` (page — message) is reported at `now`, and the alerts it calls for: `[:new
  error]` when it was not seen today, not `counted-today` by the storage, and fewer than `max-new-per-hour`
  such alerts went this hour, and the day's memory of errors (`counts/max-names`) is not full: beyond, no
  error is told new, the « many errors » alert tells the flood; `[:many n]` when the hour holds more than
  `max` errors and none was sent this hour. The window and the cap of « new error » alerts are `window-ms` and `max-new-per-hour` unless given.
  Pure."
  ([st error now max counted-today]
   (step st error now max counted-today window-ms max-new-per-hour))
  ([{:keys [seen times new-times alerted]} error now max counted-today window-ms max-new-per-hour]
   (let [today (counts/day now)
         recent #(into [] (filter (fn [t] (< (- now t) window-ms))) %)
         times (conj (recent times) now)
         new-times (recent new-times)
         seen (into #{} (filter #(= today (first %))) seen)
         room? (< (count seen) counts/max-names)
         new? (and room?
                   (not (contains? seen [today error]))
                   (not counted-today)
                   (< (count new-times) max-new-per-hour))
         many? (and (< max (count times)) (or (nil? alerted) (<= window-ms (- now alerted))))]
     [{:seen (if room? (conj seen [today error]) seen)
       :times times
       :new-times (cond-> new-times
                    new? (conj now))
       :alerted (if many? now alerted)}
      (cond-> []
        new? (conj [:new error])
        many? (conj [:many (count times)]))])))

(defn message
  "Subject and text of the alert `[kind n]`, for the error `error`; `max` the hour's maximum, `signature` the
  line that ends the text (the site's name)."
  [[kind n] error max signature]
  (case kind
    :new
    ["Nouvelle erreur JavaScript sur le site"
     (str
      "Une erreur JavaScript jamais vue aujourd'hui a été remontée par un navigateur :\n\n  "
      error
      "\n\n(page — message). Les suivantes du même jour ne sont plus signalées ; elles sont comptées"
      " dans la vue réservée /stats, tableau « Erreurs JavaScript ».\n\n-- "
      signature
      "\n")]
    :many ["Erreurs JavaScript nombreuses sur le site"
           (str n
                " erreurs JavaScript remontées en une heure (seuil : "
                max
                "), la dernière :\n\n  "
                error
                "\n\nLe détail par page et par message est dans la vue réservée /stats, tableau"
                " « Erreurs JavaScript ». Plus d'alerte de ce genre pendant une heure.\n\n-- "
                signature
                "\n")]))

(defn error-name
  "The counter of a reported error `{\"page\" \"message\"}`: its page as `counted-name` counts it, and its
  message, on one line, cut short."
  [counted-name {:strs [page message]}]
  (let [page (counted-name (when (string? page) page))
        message (-> (str message)
                    (str/replace #"[\r\n\t]+" " ")
                    str/trim)]
    (str page " — " (subs message 0 (min 150 (count message))))))
