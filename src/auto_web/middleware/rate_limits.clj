(ns auto-web.middleware.rate-limits
  "Rate limits by source, over several windows, with global capacities, slowing down then a proof of work
  before refusing (socle:REQ-SEC-007, socle:REQ-SEC-016 to socle:REQ-SEC-019). The rules, the socle's values and the
  counting are `auto-web.domain.limits`; here, what a server adds: the hash of the sources, the proofs, the clock.

  The source is the visitor's address as the host's proxy saw it (`auto-web.domain.limits/client-ip`): an IPv4 address, or the
  /64 network of an IPv6 one. It is only kept as a SHA-256 salted by each limiter (`source-key`), in memory, and forgotten
  once its windows are over (at most 24 hours after the longest one): never written to a log, never used
  for anything but these limits.

  The proof of work (`X-Proof`) is only asked of a client that says it can compute one, with the
  `X-Proof-Capable` header (`resources/auto_web/js/proof.js` sends it and answers the challenge). The challenge is
  signed by the server, which stores nothing until it is answered; an answered challenge is not accepted
  twice. A client that cannot compute (a form posted without JavaScript) is delayed instead, never refused
  before its limit."
  (:require
   [auto-core.schema       :as core-schema]
   [auto-web.domain.limits :as limits]
   [clojure.string         :as str])
  (:import (java.net InetAddress)
           (java.security MessageDigest SecureRandom)
           (java.util Arrays)
           (javax.crypto Mac)
           (javax.crypto.spec SecretKeySpec)))

(defn- random-bytes
  [n]
  (let [b (byte-array n)]
    (.nextBytes (SecureRandom.) b)
    b))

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
  found back from it, and the `salt`, the limiter's own, dies with it."
  [salt source]
  (let [[ip more] (str/split (str source) #"\|" 2)
        b (or (address-bytes ip) (.getBytes (str ip) "UTF-8"))]
    (subs (hex (if more (sha256 salt b "|" more) (sha256 salt b))) 0 16)))

(defn- hmac
  [^bytes secret ^String s]
  (let [mac (Mac/getInstance "HmacSHA256")]
    (.init mac (SecretKeySpec. secret "HmacSHA256"))
    (hex (.doFinal mac (.getBytes s "UTF-8")))))

(defn challenge
  "A new challenge, `expiry.random.signature`, alive `lifetime-ms` ([[auto-web.domain.limits/challenge-lifetime-ms]] by
  default): the server can check it later without having kept it."
  ([secret now] (challenge secret now limits/challenge-lifetime-ms))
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

(def ^:private options-schema
  "The options of a limiter that `auto-web.domain.limits/validated-rules` does not check."
  [:map
   [:source-fn {:optional true}
    ifn?]
   [:on-refusal {:optional true}
    ifn?]
   [:on-proof {:optional true}
    ifn?]
   [:too-many {:optional true}
    ifn?]
   [:clock {:optional true}
    ifn?]
   [:sleep {:optional true}
    ifn?]
   [:difficulty {:optional true}
    [:int {:min 0
           :max 256}]]
   [:challenge-lifetime-ms {:optional true}
    [:maybe pos-int?]]])

(defn- validated-options
  "Throws when an option of the limiter is not valid. The secret and the salt are never put in the exception."
  [opts]
  (core-schema/validated options-schema
                         (dissoc opts :secret :salt)
                         "Options of the rate limiter are invalid")
  (doseq [k [:secret :salt]
          :let [v (get opts k)]]
    (when-not (or (nil? v) (and (bytes? v) (pos? (alength ^bytes v))))
      (throw (ex-info "Options of the rate limiter are invalid"
                      {:error {k ["should be bytes"]}})))))

(defn rate-limiter
  "A middleware applying `rules` (see the namespace), its counts kept from one request to the next even
  when the handler it wraps is built again: create it once, wrap with it as often as needed. The rules
  and the options are checked here, once: an invalid one throws. Options:

  - `:source-fn` the request's source, default `auto-web.domain.limits/client-ip` (an account id gives
    per-account limits);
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
  - `:salt` the bytes that salt the hash of the sources, drawn at random by default;
  - `:max-delay-ms`, `:slow-ratio`, `:proof-ratio`, `:challenge-lifetime-ms` in place of the namespace's
    (`auto-web.domain.limits/normalize`, [[auto-web.domain.limits/challenge-lifetime-ms]]);
  - `:clock` returns now in ms, default the system's (tests);
  - `:sleep` waits a number of ms, default `Thread/sleep` (tests)."
  ([rules] (rate-limiter rules {}))
  ([rules
    {:keys [source-fn on-refusal on-proof too-many difficulty clock sleep secret salt]
     :or {source-fn limits/client-ip
          on-refusal (fn [_])
          on-proof (fn [_])
          too-many too-many-requests
          difficulty 16
          clock #(System/currentTimeMillis)
          sleep #(Thread/sleep (long %))}
     :as opts}]
   (validated-options opts)
   (let [rules (limits/validated-rules rules opts)
         salt (or salt (random-bytes 32))
         delay-cap (or (:max-delay-ms opts) limits/max-delay-ms)
         secret (or secret (random-bytes 32))
         lifetime-ms (or (:challenge-lifetime-ms opts) limits/challenge-lifetime-ms)
         state (atom {:counters {}
                      :answered {}
                      :swept 0})]
     (fn [handler]
       (fn [request]
         (let [src (source-key salt (source-fn request))
               now (clock)
               verdict (volatile! nil)]
           (swap! state (fn [s]
                          (let [s (if (> (- now (:swept s)) 60000)
                                    (assoc (limits/sweep s rules now) :swept now)
                                    s)
                                [s' v] (limits/hit s rules src request now)]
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
               (and proof? (get-in request [:headers limits/proof-capable-header]))
               (let [proof (get-in request [:headers limits/proof-header])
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
                   (do (swap! state limits/unhit rules src request)
                       (proof-required (challenge secret now lifetime-ms) difficulty))))
               proof? (handler (delayed request delay-cap sleep))
               delay-ms (handler (delayed request delay-ms sleep))
               :else (handler request)))))))))

(defn wrap-rate-limits
  "Wrap `handler` with a new `rate-limiter` over `rules`: for a handler built once."
  ([handler rules] (wrap-rate-limits handler rules {}))
  ([handler rules opts] ((rate-limiter rules opts) handler)))
