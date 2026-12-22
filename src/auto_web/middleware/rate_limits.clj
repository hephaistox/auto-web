(ns auto-web.middleware.rate-limits
  "Rate limits by source, over several windows, with global capacities, slowing down then a proof of work
  before refusing (socle:REQ-SEC-007, socle:REQ-SEC-016 to socle:REQ-SEC-019). The socle's values are `address-rules` and
  `fingerprint-rules`; `tune-rules` adjusts them to an environment.

  A rule is data:

  ```clojure
  {:name :contact-hour  ; unique, a keyword
   :window-ms 3600000   ; the window the count is kept over
   :max 10              ; requests allowed in the window; the next one is refused (429 + Retry-After)
   :scope :source       ; :source (default): one count per source; :global: one count for everyone
   :slow-from 8         ; optional, default 80 % of :max (`:slow-ratio`): beyond it, responses are delayed
   :proof-from 9        ; optional, default 90 % of :max (`:proof-ratio`, :source scope only): beyond it, a
                        ; proof of work
   :match (fn [req] …)} ; the requests counted; default every request
  ```

  The source is the visitor's address as the host's proxy saw it (`client-ip`): an IPv4 address, or the
  /64 network of an IPv6 one. It is only kept as a salted SHA-256 (`source-key`), in memory, and forgotten
  once its windows are over (at most 24 hours after the longest one): never written to a log, never used
  for anything but these limits.

  The proof of work (`proof-header`) is only asked of a client that says it can compute one, with the
  `X-Proof-Capable` header (`public/js/proof.js` sends it and answers the challenge). The challenge is
  signed by the server, which stores nothing until it is answered; an answered challenge is not accepted
  twice. A client that cannot compute (a form posted without JavaScript) is delayed instead, never refused
  before its limit."
  (:require
   [clojure.string :as str])
  (:import (java.net InetAddress)
           (java.security MessageDigest SecureRandom)
           (java.util Arrays)
           (javax.crypto Mac)
           (javax.crypto.spec SecretKeySpec)))

(def day-ms (* 24 60 60 1000))

;; ---------------------------------------------------------------------------
;; Source
;; ---------------------------------------------------------------------------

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

(defn- random-bytes
  [n]
  (let [b (byte-array n)]
    (.nextBytes (SecureRandom.) b)
    b))

(defonce ^:private salt (random-bytes 32))

(defn- hex [^bytes b] (apply str (map #(format "%02x" %) b)))

(defn- sha256
  ^bytes [& parts]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (doseq [p parts] (.update md (if (string? p) (.getBytes ^String p "UTF-8") ^bytes p)))
    (.digest md)))

(defn- address-bytes
  "The bytes of the address `s` writes, an IPv6 one cut to its /64 network; nil when `s` is not an address.
  Only a literal address is given to `InetAddress`: any other text would be looked up as a host name, a
  network call on a value the client chose."
  [s]
  (let [s (str/replace (str s) #"^\[|\]$" "")]
    (when (or (re-matches #"\d{1,3}(?:\.\d{1,3}){3}" s)
              (and (str/includes? s ":") (re-matches #"[0-9a-fA-F:.]{2,45}" s)))
      (try (let [b (.getAddress (InetAddress/getByName s))]
             (if (= 16 (count b)) (Arrays/copyOf b 8) b))
           (catch Exception _ nil)))))

(defn source-key
  "The fingerprint of `source`: an address, or an address followed by `|` and what else tells the caller
  apart (`fingerprint`). The address counts whole when IPv4, as its /64 network when IPv6 (a subscriber
  gets the whole /64); any other text counts as written. Salted SHA-256, cut short: the source cannot be
  found back from it, and the salt, drawn at start, dies with the process."
  [source]
  (let [[ip more] (str/split (str source) #"\|" 2)
        b (or (address-bytes ip) (.getBytes (str ip) "UTF-8"))]
    (subs (hex (if more (sha256 salt b "|" more) (sha256 salt b))) 0 16)))

;; ---------------------------------------------------------------------------
;; Rules of the socle
;; ---------------------------------------------------------------------------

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
            (update rule :max #(max 1 (long (Math/round (* factor (double %))))))))
        rules))

;; ---------------------------------------------------------------------------
;; Counting
;; ---------------------------------------------------------------------------

(def max-delay-ms
  "The longest delay put on a response near a limit, or on a client that cannot compute a proof, unless the
  limiter is given another (`:max-delay-ms`). Several limiters in a row share it: a request is never delayed
  longer in all (`delayed`)."
  2000)

(def slow-ratio "The share of a rule's `:max` beyond which responses are delayed, by default." 0.8)
(def proof-ratio
  "The share of a rule's `:max` beyond which a proof of work is asked, by default."
  0.9)

(defn- seconds [ms] (long (Math/ceil (/ ms 1000.0))))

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

;; ---------------------------------------------------------------------------
;; Proof of work
;; ---------------------------------------------------------------------------

(def proof-header "x-proof")
(def proof-capable-header "x-proof-capable")

(def challenge-lifetime-ms "How long a challenge can be answered, by default." (* 5 60 1000))

(defn- hmac
  [^bytes secret ^String s]
  (let [mac (Mac/getInstance "HmacSHA256")]
    (.init mac (SecretKeySpec. secret "HmacSHA256"))
    (hex (.doFinal mac (.getBytes s "UTF-8")))))

(defn challenge
  "A new challenge, `expiry.random.signature`, alive `lifetime-ms` ([[challenge-lifetime-ms]] by default): the
  server can check it later without having kept it."
  ([secret now] (challenge secret now challenge-lifetime-ms))
  ([secret now lifetime-ms]
   (let [body (str (+ now lifetime-ms) "." (hex (random-bytes 12)))]
     (str body "." (hmac secret body)))))

(defn- leading-zero-bits
  [^bytes b]
  (loop [i 0
         n 0]
    (if (= i (alength b))
      n
      (let [v (bit-and 0xff (aget b i))]
        (if (zero? v) (recur (inc i) (+ n 8)) (+ n (- (Integer/numberOfLeadingZeros v) 24)))))))

(defn valid-proof?
  "Whether `proof`, `challenge:nonce`, answers a challenge signed with `secret`, still alive at `now`,
  with a SHA-256 of `challenge:nonce` starting with `difficulty` zero bits."
  [secret difficulty proof now]
  (let [[c nonce] (some-> proof
                          (str/split #":" 2))
        [expiry random sig] (some-> c
                                    (str/split #"\." 3))]
    (boolean (and nonce
                  sig
                  (re-matches #"\d{1,15}" expiry)
                  (< now (parse-long expiry))
                  (MessageDigest/isEqual (.getBytes ^String sig "UTF-8")
                                         (.getBytes ^String (hmac secret (str expiry "." random))
                                                    "UTF-8"))
                  (<= difficulty (leading-zero-bits (sha256 (str c ":" nonce))))))))

;; ---------------------------------------------------------------------------
;; Middleware
;; ---------------------------------------------------------------------------

(defn too-many-requests
  "The default refusal: 429, and when to come back."
  [retry-after _request]
  {:status 429
   :headers {"Content-Type" "text/plain; charset=utf-8"
             "Retry-After" (str retry-after)
             "Cache-Control" "no-store"}
   :body "Too many requests"})

(defn- proof-required
  [challenge difficulty]
  {:status 428
   :headers {"Content-Type" "application/json; charset=utf-8"
             "Cache-Control" "no-store"}
   :body (format "{\"challenge\":\"%s\",\"difficulty\":%d}" challenge difficulty)})

(defn delayed
  "`request` once it has waited `ms` in all: only what it has not waited yet in an earlier limiter is slept
  (`sleep`), so limiters in a row delay a request by the longest of their delays, not by their sum."
  [request ms sleep]
  (let [done (::delayed-ms request 0)
        more (max 0 (- ms done))]
    (when (pos? more) (sleep more))
    (assoc request ::delayed-ms (+ done more))))

(defn rate-limiter
  "A middleware applying `rules` (see the namespace), its counts kept from one request to the next even
  when the handler it wraps is built again: create it once, wrap with it as often as needed. Options:

  - `:source-fn` the request's source, default `client-ip` (an account id gives per-account limits);
  - `:on-refusal` called with `{:source :rule :global :retry-after :request}` on each refusal, for the
    security log (the source is its fingerprint);
  - `:on-proof` called with `{:source :request :supplied? :valid?}` when a proof is asked or checked:
    `:supplied?` and not `:valid?` is a proof that was made up, expired or already used;
  - `:too-many` builds the refusal from the seconds to wait and the request, default `too-many-requests`;
  - `:difficulty` of the proof of work, in leading zero bits of a SHA-256, default 16 (about a second in
    a browser);
  - `:secret` the bytes that sign the challenges, drawn at random by default. Limiters in a row are given
    the same one: the proof a client computed for the first is then accepted by the next, each still
    accepting it once;
  - `:max-delay-ms`, `:slow-ratio`, `:proof-ratio`, `:challenge-lifetime-ms` in place of the namespace's
    (`normalize`, [[challenge-lifetime-ms]]);
  - `:clock` returns now in ms, default the system's (tests);
  - `:sleep` waits a number of ms, default `Thread/sleep` (tests)."
  ([rules] (rate-limiter rules {}))
  ([rules
    {:keys [source-fn on-refusal on-proof too-many difficulty clock sleep secret]
     :or {source-fn client-ip
          on-refusal (fn [_])
          on-proof (fn [_])
          too-many too-many-requests
          difficulty 16
          clock #(System/currentTimeMillis)
          sleep #(Thread/sleep (long %))}
     :as opts}]
   (let [rules (normalize rules opts)
         delay-cap (or (:max-delay-ms opts) max-delay-ms)
         secret (or secret (random-bytes 32))
         lifetime-ms (or (:challenge-lifetime-ms opts) challenge-lifetime-ms)
         state (atom {:counters {}
                      :answered {}
                      :swept 0})]
     (fn [handler]
       (fn [request]
         (let [src (source-key (source-fn request))
               now (clock)
               verdict (volatile! nil)]
           (swap! state (fn [s]
                          (let [s (if (> (- now (:swept s)) 60000)
                                    (assoc (sweep s rules now) :swept now)
                                    s)
                                [s' v] (hit s rules src request now)]
                            (vreset! verdict v)
                            s')))
           (let [{:keys [retry-after proof? delay-ms]
                  :as v}
                 @verdict]
             (cond
               retry-after (do (on-refusal (assoc (select-keys v [:rule :global :retry-after])
                                                  :source src
                                                  :request request))
                               (too-many retry-after request))
               (and proof? (get-in request [:headers proof-capable-header]))
               (let [proof (get-in request [:headers proof-header])
                     c (some-> proof
                               (str/split #":" 2)
                               first)
                     fresh? (and c
                                 (valid-proof? secret difficulty proof now)
                                 ;; claimed here, atomically: an answer is good for one request
                                 (let [[before _] (swap-vals! state
                                                              update
                                                              :answered
                                                              #(if (contains? % c)
                                                                 %
                                                                 (assoc % c (+ now lifetime-ms))))]
                                   (not (contains? (:answered before) c))))]
                 (on-proof {:source src
                            :request request
                            :supplied? (some? proof)
                            :valid? (boolean fresh?)})
                 (if fresh?
                   (handler request)
                   (do (swap! state unhit rules src request)
                       (proof-required (challenge secret now lifetime-ms) difficulty))))
               proof? (handler (delayed request delay-cap sleep))
               delay-ms (handler (delayed request delay-ms sleep))
               :else (handler request)))))))))

(defn wrap-rate-limits
  "Wrap `handler` with a new `rate-limiter` over `rules`: for a handler built once."
  ([handler rules] (wrap-rate-limits handler rules {}))
  ([handler rules opts] ((rate-limiter rules opts) handler)))
