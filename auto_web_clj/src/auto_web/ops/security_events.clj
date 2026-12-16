(ns auto-web.ops.security-events
  "Security events: logged as one structured line each (socle REQ-SEC-013), counted, and alerted on past a
  threshold (REQ-JRN-011, REQ-JRN-013).

  The source of an event is the address the rate limits count (`rate-limits/client-ip`: the last public
  address the host's proxy saw, never one the client wrote itself). It is logged hashed, never in clear
  (REQ-SEC-019): enough to tell one source from many, not to name it. The salt is drawn when the tracker is made and kept in memory only, so a hash is
  meaningless outside this run of the server.

  The application makes one `tracker`, with its thresholds (`{kind {:max n :window-ms m}}`), its clock, what
  an alert does (`:alert!`, given a subject and a text: an e-mail to the operator, say), the internal
  identifier of the signed-in user of a request (`:user-fn`), and what else an event does (`:on-event!`:
  count it by page and entry point, say)."
  (:require
   [auto-core.log                   :as core-log]
   [auto-web.middleware.rate-limits :as rl]
   [clojure.string                  :as str])
  (:import (java.security MessageDigest SecureRandom)))

(def default-alert-every-ms
  "At most one alert of a kind in this time: an attack lasting an hour sends one alert, not hundreds."
  (* 60 60 1000))

(def default-window-ms
  "The window of a kind of event that has no threshold: it is logged and counted, never alerted on."
  (* 60 60 1000))

(defn tracker
  "A tracker of security events. `:thresholds` `{kind {:max n :window-ms m}}`; `:alert!` `(fn [subject text])`,
  called on its own thread; `:clock` the time in ms (`System/currentTimeMillis` by default); `:alert-every-ms`;
  `:source-fn` the source of a request, `rate-limits/client-ip` by default; `:user-fn` the internal identifier
  of the user signed in on a request, `nil` when none (socle REQ-SEC-013); `:on-event!` `(fn [kind req])`,
  called on each event."
  [{:keys [thresholds alert! clock alert-every-ms source-fn user-fn on-event!]}]
  {:thresholds (or thresholds {})
   :source-fn (or source-fn rl/client-ip)
   :user-fn (or user-fn (constantly nil))
   :on-event! (or on-event! (fn [_ _]))
   :alert! (or alert! (fn [_ _]))
   :clock (or clock #(System/currentTimeMillis))
   :alert-every-ms (or alert-every-ms default-alert-every-ms)
   :salt (let [b (byte-array 16)]
           (.nextBytes (SecureRandom.) b)
           b)
   :state (atom {:events {}
                 :alerted {}})})

(defn source-hash
  "A short hash of the source address `ip`, salted by `tracker`."
  [{:keys [salt]} ip]
  (let [d (MessageDigest/getInstance "SHA-256")]
    (.update d ^bytes salt)
    (.update d (.getBytes (str ip) "UTF-8"))
    (->> (.digest d)
         (take 6)
         (map #(format "%02x" %))
         (apply str))))

(defn event-count
  "Events of `kind` still within its window."
  [{:keys [state]} kind]
  (count (get-in @state [:events kind])))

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
  (REQ-JRN-013, REQ-SEC-019)."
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

(defn event!
  "Log a security event of `kind` caused by `req`, with the date, the hashed source, the entry point, the
  reason (`detail`, optional, cut to one short line) and the internal identifier of the signed-in user if any
  (socle REQ-SEC-013); count it, and alert if the count passes the threshold of its kind."
  ([tracker kind req] (event! tracker kind req nil))
  ([{:keys [thresholds alert! clock alert-every-ms state source-fn user-fn on-event!]
     :as tracker}
    kind
    req
    detail]
   (let [now (clock)
         source (source-hash tracker (source-fn req))
         [_ after] (swap-vals! state
                               #(record thresholds
                                        %
                                        kind
                                        now
                                        source
                                        (some-> detail
                                                one-line)
                                        (some->> (:uri req)
                                                 one-line
                                                 (str (some-> (:request-method req)
                                                              name
                                                              str/upper-case)
                                                      " "))))]
     (core-log/warn (str "security-event kind="
                         (name kind)
                         " source="
                         source
                         " method="
                         (some-> (:request-method req)
                                 name)
                         " uri="
                         (one-line (:uri req))
                         (when detail (str " detail=" (one-line detail)))
                         (some->> (user-fn req)
                                  one-line
                                  (str " user="))))
     (try (on-event! kind req)
          (catch Exception e
            (core-log/warn (str "security-event: on-event! failed: " (.getName (class e))))))
     (when (alert? thresholds alert-every-ms after kind now)
       (swap! state assoc-in [:alerted kind] now)
       (let [events (get-in after [:events kind])]
         (core-log/error (str "security-alert kind=" (name kind) " count=" (count events)))
         (future (alert! (str "Alerte de sécurité : " (name kind))
                         (message thresholds kind events))))))))

(def default-refusals
  "The refusals [[wrap-security-events]] records, by status: an oversized request."
  {413 :oversized-request
   431 :oversized-request})

(def generic-refusals
  "The generic refusals a site records too, with [[default-refusals]], when nothing else does (socle
  REQ-SEC-013): a request rejected, an authentication failed, an access refused."
  {400 :rejected-request
   401 :authentication-failure
   403 :access-refused})

(defn wrap-security-events
  "Record the refusals the guards answer with, `{status kind}`, [[default-refusals]] unless given: an
  oversized request (413, 431) as `:oversized-request`; a site adds [[generic-refusals]] for the 400, 401 and
  403 that no handler records itself. A rate-limit refusal is recorded by the rate limiter's `:on-refusal`,
  which knows the rule."
  ([handler tracker] (wrap-security-events handler tracker default-refusals))
  ([handler tracker refusals]
   (fn [req]
     (let [resp (handler req)]
       (when-let [kind (get refusals (:status resp))] (event! tracker kind req))
       resp))))
