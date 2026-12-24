(ns auto-web.ops.security-events
  "Security events: logged as one structured line each (socle:REQ-SEC-013), counted, and alerted on past a
  threshold (socle:REQ-JRN-011, socle:REQ-JRN-013).

  The source of an event is the address the rate limits count (`auto-web.domain.limits/client-ip`: the last public
  address the host's proxy saw, never one the client wrote itself). It is logged hashed, never in clear
  (socle:REQ-SEC-019): enough to tell one source from many, not to name it. The salt is drawn when the tracker is made and kept in memory only, so a hash is
  meaningless outside this run of the server.

  The application makes one `tracker`, with its thresholds (`{kind {:max n :window-ms m}}`), its clock, what
  an alert does (`:alert!`, given a subject and a text: an e-mail to the operator, say), and what else an
  event does (`:on-event!`: count it by page and entry point, say). No identifier of a user is logged, signed
  in or not."
  (:require
   [auto-core.log                   :as core-log]
   [auto-core.schema                :as core-schema]
   [auto-web.domain.limits          :as limits]
   [auto-web.domain.security-events :as events]
   [auto-web.middleware             :as middleware]
   [clojure.string                  :as str])
  (:import (java.security MessageDigest SecureRandom)))

(def ^:private tracker-schema
  (into [:map
         [:thresholds {:optional true}
          [:maybe events/thresholds-schema]]
         [:alert-every-ms {:optional true}
          [:maybe nat-int?]]]
        (map (fn [k] [k {:optional true}
                      [:maybe ifn?]]))
        [:alert! :clock :source-fn :on-event!]))

(defn tracker
  "A tracker of security events. `:thresholds` `{kind {:max n :window-ms m}}`; `:alert!` `(fn [subject text])`,
  called on its own thread; `:clock` the time in ms (`System/currentTimeMillis` by default); `:alert-every-ms`;
  `:source-fn` the source of a request, `auto-web.domain.limits/client-ip` by default; `:on-event!` `(fn [kind req])`,
  called on each event. Checked here, once: an invalid one throws."
  [{:keys [thresholds alert! clock alert-every-ms source-fn on-event!]
    :as opts}]
  (core-schema/validated tracker-schema
                         opts
                         "Options of the tracker of security events are invalid")
  {:thresholds (or thresholds {})
   :source-fn (or source-fn limits/client-ip)
   :on-event! (or on-event! (fn [_ _]))
   :alert! (or alert! (fn [_ _]))
   :clock (or clock #(System/currentTimeMillis))
   :alert-every-ms (or alert-every-ms events/default-alert-every-ms)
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

(defn event!
  "Log a security event of `kind` caused by `req`, with the date, the hashed source, the entry point, the
  reason (`detail`, optional, cut to one short line), never who the user is (socle:REQ-SEC-013, without its
  identifier of the user); count it, and alert if the count passes the threshold of its kind."
  ([tracker kind req] (event! tracker kind req nil))
  ([{:keys [thresholds alert! clock alert-every-ms state source-fn on-event!]
     :as tracker}
    kind
    req
    detail]
   (let [now (clock)
         source (source-hash tracker (source-fn req))
         [_ after] (swap-vals! state
                               #(events/record thresholds
                                               %
                                               kind
                                               now
                                               source
                                               (some-> detail
                                                       events/one-line)
                                               (some->> (:uri req)
                                                        events/one-line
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
                         (events/one-line (:uri req))
                         (when detail (str " detail=" (events/one-line detail)))))
     (try (on-event! kind req)
          (catch Exception e
            (core-log/warn (str "security-event: on-event! failed: "
                                (middleware/exception-trace e)))))
     (when (events/alert? thresholds alert-every-ms after kind now)
       (swap! state assoc-in [:alerted kind] now)
       (let [events (get-in after [:events kind])]
         (core-log/error (str "security-alert kind=" (name kind) " count=" (count events)))
         (future (alert! (str "Alerte de sécurité : " (name kind))
                         (events/message thresholds kind events))))))))

(defn wrap-security-events
  "Record the refusals the guards answer with, `{status kind}`, [[auto-web.domain.security-events/default-refusals]] unless given: an
  oversized request (413, 431) as `:oversized-request`; a site adds [[auto-web.domain.security-events/generic-refusals]] for the 400, 401 and
  403 that no handler records itself. A rate-limit refusal is recorded by the rate limiter's `:on-refusal`,
  which knows the rule."
  ([handler tracker] (wrap-security-events handler tracker events/default-refusals))
  ([handler tracker refusals]
   (core-schema/validated [:map
                           [:handler ifn?]
                           [:tracker [:map [:state :any] [:salt :any]]]
                           [:refusals [:map-of :int :keyword]]]
                          {:handler handler
                           ;; its salt stays out of an exception
                           :tracker (if (:salt tracker)
                                      {:state true
                                       :salt true}
                                      tracker)
                           :refusals refusals}
                          "Parameters of wrap-security-events are invalid")
   (fn [req]
     (let [resp (handler req)]
       (when-let [kind (get refusals (:status resp))] (event! tracker kind req))
       resp))))
