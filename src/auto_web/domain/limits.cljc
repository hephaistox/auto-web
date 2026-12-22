(ns auto-web.domain.limits
  "The rules of the rate limits and how a request is counted against them (socle:REQ-SEC-007, socle:REQ-SEC-016 to
  socle:REQ-SEC-018): data and pure functions, the same on every platform. `auto-web.middleware.rate-limits` applies
  them to a server's requests, with its clock, its hashes and its proofs.

  A rule is data:

  ```clojure
  {:name :contact-hour  ; unique, a keyword
   :window-ms 3600000   ; the window the count is kept over
   :max 10              ; requests allowed in the window; the next one is refused (429 + Retry-After)
   :scope :source       ; :source (default): one count per source; :global: one count for everyone
   :slow-from 8         ; optional, default 80 % of :max (`:slow-ratio`): beyond it, responses are delayed
   :proof-from 9        ; optional, default 90 % of :max (`:proof-ratio`, :source scope only): beyond it, a
                        ; proof of work; above :max, none is ever asked
   :match (fn [req] …)} ; the requests counted; default every request
  ```"
  (:require
   [auto-core.schema :as core-schema]
   [clojure.math     :as math]
   [clojure.string   :as str]))

(def day-ms (* 24 60 60 1000))

(defn private-address?
  "An address of an internal network (a load balancer, a relay of the host), never a visitor's."
  [ip]
  (boolean
   (re-find
    #"^(10\.|127\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.|169\.254\.|::1$|\[?0:0:0:0:0:0:0:1\]?$|f[cd][0-9a-f]{2}:|fe80:)"
    (str/lower-case ip))))

(defn client-ip
  "The visitor's address. Behind a proxy, the last public address of `X-Forwarded-For`: each relay
  appends the address that talks to it, so the first ones come from the client and may be made up.
  Internal addresses are skipped, so all visitors are never mistaken for one relay of the host."
  [request]
  (or (some->> (get-in request [:headers "x-forwarded-for"])
               (#(str/split % #","))
               (map str/trim)
               (remove str/blank?)
               reverse
               (remove private-address?)
               first)
      (:remote-addr request)))

(defn fingerprint
  "The caller as far as the request tells: its address (`client-ip`), browser and language. A `:source-fn`
  for the socle's fingerprint level, used with `fingerprint-rules`; it lacks the TLS fingerprint, which ends
  at the host's proxy."
  [request]
  (str (client-ip request)
       "|" (get-in request [:headers "user-agent"])
       "|" (get-in request [:headers "accept-language"])))

(def ^:private second-ms 1000)

(def ^:private minute-ms (* 60 second-ms))

(def ^:private hour-ms (* 60 minute-ms))

(def address-rules
  "The socle's limits for an address (socle:REQ-SEC-016): generous, an address may be shared by many people.
  An application adds its own rules for each entry point."
  [{:name :second
    :window-ms second-ms
    :max 100}
   {:name :minute
    :window-ms minute-ms
    :max 1500}
   {:name :hour
    :window-ms hour-ms
    :max 15000}
   {:name :day
    :window-ms day-ms
    :max 100000}])

(def fingerprint-rules
  "The socle's limits for a fingerprint (socle:REQ-SEC-016), see `fingerprint`: stricter than an address's, it
  tells apart the people behind one address."
  [{:name :fp-second
    :window-ms second-ms
    :max 20}
   {:name :fp-minute
    :window-ms minute-ms
    :max 300}
   {:name :fp-hour
    :window-ms hour-ms
    :max 3000}
   {:name :fp-day
    :window-ms day-ms
    :max 20000}])

(defn tune-rules
  "`rules` with each rule's `overrides` applied (`{rule-name {:max n :window-ms m}}`, other keys ignored),
  then every `:max` multiplied by `factor`, never below 1. Lets the environment raise or lower the limits
  without changing the code: an audit raises them, a host fixes its own values."
  [rules factor overrides]
  (mapv (fn [{:keys [name]
              :as rule}]
          (let [rule (merge rule (select-keys (get overrides name) [:max :window-ms]))]
            (update rule :max #(max 1 (math/round (* 1.0 factor %))))))
        rules))

(def max-delay-ms
  "The longest delay put on a response near a limit, or on a client that cannot compute a proof, unless the
  limiter is given another (`:max-delay-ms`). Several limiters in a row share it: a request is never delayed
  longer in all (`delayed`)."
  2000)

(def slow-ratio "The share of a rule's `:max` beyond which responses are delayed, by default." 0.8)

(def proof-ratio
  "The share of a rule's `:max` beyond which a proof of work is asked, by default."
  0.9)

(defn- seconds [ms] (long (math/ceil (/ ms 1000.0))))

(defn normalize
  "`rules` with their defaults filled in. `opts`, all optional: `:slow-ratio`, `:proof-ratio` and
  `:max-delay-ms`, in place of the namespace's."
  ([rules] (normalize rules {}))
  ([rules opts]
   (let [slow (or (:slow-ratio opts) slow-ratio)
         proof (or (:proof-ratio opts) proof-ratio)
         delay-cap (or (:max-delay-ms opts) max-delay-ms)]
     (mapv (fn [{:keys [max scope]
                 :as r}]
             (merge {:scope :source
                     :match (constantly true)
                     :slow-from (long (* slow max))
                     :max-delay-ms delay-cap}
                    (when (not= :global scope) {:proof-from (long (* proof max))})
                    r))
           rules))))

(defn hit
  "Count `request` of source `src` at `now` (ms) against the normalized `rules`. Returns `[state' verdict]`:

  - nil: it goes through;
  - `{:retry-after s :rule name}`: refused, a limit is reached (`:global true` for a global one);
  - `{:proof? true :delay-ms ms}`: past a proof threshold; `:delay-ms` alone: past a slow-down one.

  A refused request is not counted: a source that waits gets its window back."
  [state rules src request now]
  (let [{:keys [counters refused proof? delay]}
        (reduce (fn [acc
                     {:keys [name window-ms max slow-from proof-from scope match]
                      delay-cap :max-delay-ms}]
                  (if-not (match request)
                    acc
                    (let [k [(if (= :global scope) :global src) name]
                          {:keys [start count]} (get-in acc [:counters k])
                          {:keys [start count]
                           :as c}
                          (if (and start (< (- now start) window-ms))
                            {:start start
                             :count (inc count)}
                            {:start now
                             :count 1})]
                      (cond
                        (> count max) (update acc
                                              :refused
                                              (fn [r]
                                                (let [retry (- (+ start window-ms) now)]
                                                  (if (and r (>= (:retry-ms r) retry))
                                                    r
                                                    {:retry-ms retry
                                                     :rule name
                                                     :global (= :global scope)}))))
                        :else (cond-> (assoc-in acc [:counters k] c)
                                (and proof-from (> count proof-from)) (assoc :proof? true)
                                (> count slow-from)
                                (update :delay
                                        (fnil clojure.core/max 0)
                                        (min delay-cap
                                             (quot (* delay-cap (- count slow-from))
                                                   (clojure.core/max 1 (- max slow-from))))))))))
                {:counters (:counters state)}
                rules)]
    (cond
      refused [state
               (cond-> {:retry-after (seconds (:retry-ms refused))
                        :rule (:rule refused)}
                 (:global refused) (assoc :global true))]
      proof? [(assoc state :counters counters)
              {:proof? true
               :delay-ms (or delay 0)}]
      (and delay (pos? delay)) [(assoc state :counters counters) {:delay-ms delay}]
      :else [(assoc state :counters counters) nil])))

(defn unhit
  "`state` without the count of `request` of source `src`: a request answered with a challenge was not
  served, it does not use up the limit its answer will be counted against."
  [state rules src request]
  (reduce (fn [st {:keys [name scope match]}]
            (let [k [(if (= :global scope) :global src) name]]
              (if (and (match request)
                       (get-in st [:counters k]))
                (update-in st [:counters k :count] #(max 0 (dec %)))
                st)))
          state
          rules))

(defn sweep
  "Forget the counts whose window is over, and the answered challenges that have expired."
  [state rules now]
  (let [windows (into {} (map (juxt :name :window-ms)) rules)]
    (-> state
        (update
         :counters
         #(into {} (filter (fn [[[_ rule] {:keys [start]}]] (< (- now start) (windows rule 0)))) %))
        (update :answered #(into {} (filter (fn [[_ expiry]] (< now expiry))) %)))))

(def proof-header "x-proof")

(def proof-capable-header "x-proof-capable")

(def challenge-lifetime-ms "How long a challenge can be answered, by default." (* 5 60 1000))

;; ---------------------------------------------------------------------------
;; Validation, once, when a limiter is made
;; ---------------------------------------------------------------------------

(def rules-schema
  "The rules a limiter accepts: each lets at least one request through, over a window that lasts, under a name of its
  own (two rules of one name would share their counts)."
  [:and
   [:sequential
    [:map
     [:name :keyword]
     [:window-ms pos-int?]
     [:max pos-int?]
     [:scope {:optional true}
      [:enum :source :global]]
     [:slow-from {:optional true}
      nat-int?]
     [:proof-from {:optional true}
      nat-int?]
     [:max-delay-ms {:optional true}
      nat-int?]
     [:match {:optional true}
      ifn?]]]
   [:fn {:error/message "two rules have the same name"}
    (fn [rules] (or (empty? rules) (apply distinct? (map :name rules))))]])

(def options-schema
  "The settings of a limiter that `normalize` reads."
  [:map
   [:slow-ratio {:optional true}
    [:maybe [:and number? [:>= 0]]]]
   [:proof-ratio {:optional true}
    [:maybe [:and number? [:>= 0]]]]
   [:max-delay-ms {:optional true}
    [:maybe nat-int?]]])

(def ^:private ordered-schema
  "A source is slowed down before a proof is asked of it."
  [:sequential
   [:fn {:error/message
         ":slow-from is beyond :proof-from: a proof would be asked before slowing down"}
    (fn [{:keys [slow-from proof-from]}] (or (nil? proof-from) (<= slow-from proof-from)))]])

(defn validated-rules
  "`rules` as [[normalize]] fills them in with `opts`; throws an `ex-info` when a rule or an option is not valid. A
  limiter calls it once, when it is made (socle:REQ-BIB-005)."
  [rules opts]
  (core-schema/validated options-schema
                         (select-keys opts [:slow-ratio :proof-ratio :max-delay-ms])
                         "Options of the rate limiter are invalid")
  (core-schema/validated ordered-schema
                         (normalize (core-schema/validated rules-schema
                                                           (vec rules)
                                                           "Rules of the rate limiter are invalid")
                                    opts)
                         "Thresholds of the rate limiter are out of order"))
