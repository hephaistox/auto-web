(ns auto-web.ops.js-errors
  "The operator is told of the JavaScript errors the visitors' browsers report (socle:REQ-JRW-005):

  - a **new error** — a page + message not yet seen today (UTC) — is told once, so at most once per error
    and per day; one already counted today by the application's storage (before a restart) is not new;
  - **many errors** — more than the application's maximum within an hour — are told once, at most once an
    hour.

  An alert gives the page, the message and the count, nothing about the visitors. An error reported by a
  robot (a headless browser: an audit, a scanner) or by the operator's monitor is counted, never told.

  Which errors call for an alert, and its text, are `auto-web.domain.js-errors`.

  The application makes one `watcher` and calls `reported!` for each error it counted."
  (:require
   [auto-core.log             :as core-log]
   [auto-core.schema          :as core-schema]
   [auto-web.domain.counts    :as counts]
   [auto-web.domain.js-errors :as js-errors]))

(def ^:private watcher-schema
  (into [:map
         [:signature {:optional true}
          [:maybe :string]]]
        (map (fn [k] [k {:optional true}
                      [:maybe ifn?]]))
        [:max-per-hour :window-ms :max-new-per-hour :counted-today? :alert! :monitor? :clock]))

(defn watcher
  "`:max-per-hour` `(fn [])`; `:window-ms` `(fn [])`, the span of the counts (`window-ms`);
  `:max-new-per-hour` `(fn [])`, « new error » alerts in that span at most (`max-new-per-hour`);
  `:counted-today?` `(fn [day error])`, whether the storage already counts it today; `:alert!`
  `(fn [subject text])`, called on its own thread; `:monitor?` `(fn [req])`; `:clock`; `:signature`. Checked here, once: an invalid
  one throws."
  [{:keys [max-per-hour window-ms max-new-per-hour counted-today? alert! monitor? clock signature]
    :as opts}]
  (core-schema/validated watcher-schema
                         opts
                         "Options of the watcher of JavaScript errors are invalid")
  {:max-per-hour (or max-per-hour (constantly 50))
   :window (or window-ms (constantly js-errors/window-ms))
   :max-new (or max-new-per-hour (constantly js-errors/max-new-per-hour))
   :counted-today? (or counted-today? (constantly false))
   :alert! (or alert! (fn [_ _]))
   :monitor? (or monitor? (constantly false))
   :clock (or clock #(System/currentTimeMillis))
   :signature (or signature "")
   :state (atom js-errors/fresh)})

(defn reported!
  "`error` (page — message) was reported by `req`: alert if it calls for it. The storage is asked once per
  error and per run, outside the state's update."
  [{:keys [max-per-hour window max-new counted-today? alert! monitor? clock signature state]}
   req
   error]
  (when-not (or (monitor? req) (counts/bot? (get-in req [:headers "user-agent"])))
    (let [now (clock)
          max (max-per-hour)
          window (window)
          max-new (max-new)
          counted (and (not (js-errors/seen? @state error now))
                       (counted-today? (counts/day now) error))
          alerts (volatile! nil)]
      (swap! state (fn [st]
                     (let [[st' as] (js-errors/step st error now max counted window max-new)]
                       (vreset! alerts as)
                       st')))
      (doseq [a @alerts]
        (core-log/warn (str "js-error alert " (name (first a))))
        (future (apply alert! (js-errors/message a error max signature)))))))
