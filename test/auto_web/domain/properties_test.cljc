(ns auto-web.domain.properties-test
  "What holds whatever the input, checked on generated ones (socle:REQ-STR-001): the invariants of the domain model and
  the requirements that hold for each source, name, text or address."
  (:require
   [auto-web.domain.counts          :as counts]
   [auto-web.domain.csp-report      :as csp-report]
   [auto-web.domain.js-errors       :as js-errors]
   [auto-web.domain.limits          :as limits]
   [auto-web.domain.security-events :as events]
   [auto-web.domain.stats-page      :as stats-page]
   [auto-web.domain.vigie           :as vigie]
   [auto-web.http-request.lang      :as http-lang]
   [auto-web.lang                   :as lang]
   [clojure.string                  :as str]
   [clojure.test.check.clojure-test :refer [defspec]]
   [clojure.test.check.generators   :as gen]
   [clojure.test.check.properties   :as prop]))

(def ^:private langs #{:fr :en :pl})

(def ^:private text
  "A text, often holding what breaks a line, a page or an address."
  (gen/fmap str/join
            (gen/vector (gen/one-of
                         [gen/string
                          (gen/elements
                           ["\n" "\r" "\t" " " "<script>" "\"" "'" "&" "é" "/" "?" "#"])])
                        0
                        12)))

(defn- refused?
  "Does making a limiter of `rules` with `opts` throw?"
  [rules opts]
  (try (limits/validated-rules rules opts)
       false
       (catch #?(:clj Exception
                 :cljs :default)
         _
         true)))

;; ---------------------------------------------------------------------------
;; Rate limits
;; ---------------------------------------------------------------------------

(def ^:private rule
  (gen/let [window-ms (gen/choose 1 100000)
            max (gen/choose 1 200)
            scope (gen/elements [:source :global])]
    {:name :rule
     :window-ms window-ms
     :max max
     :scope scope}))

(def ^:private hits
  "Requests in the order of time: the source of each and the time since the one before."
  (gen/vector (gen/tuple (gen/elements ["a" "b" "c"]) (gen/choose 0 2000)) 1 80))

(defn- play
  "The verdict of each of `hits` against `rules`: `[[source now verdict]]`."
  [rules hits]
  (->> hits
       (reductions (fn [[state now _] [source elapsed]]
                     (let [now (+ now elapsed)
                           [state verdict] (limits/hit state rules source {} now)]
                       [state now [source now verdict]]))
                   [{} 0 nil])
       rest
       (map peek)))

(defspec a-rule-lets-at-least-one-request-in-test
         200
         (prop/for-all [rule rule max (gen/choose -5 5) window-ms (gen/choose -5 5)]
                       (= (or (< max 1) (< window-ms 1))
                          (refused? [(assoc rule :max max :window-ms window-ms)] {}))))

(defspec a-source-is-slowed-down-before-a-proof-is-asked-test
         200
         (prop/for-all [rule rule slow (gen/choose 0 100) proof (gen/choose 0 100)]
                       (let [opts {:slow-ratio (/ slow 100.0)
                                   :proof-ratio (/ proof 100.0)}]
                         (if (refused? [rule] opts)
                           (< proof slow)
                           (every? (fn [{:keys [slow-from proof-from max]}]
                                     (or (nil? proof-from) (<= slow-from proof-from max)))
                                   (limits/validated-rules [rule] opts))))))

(defspec never-more-requests-than-the-limit-in-a-window-test
         200
         (prop/for-all
          [rule rule hits hits]
          (let [{:keys [window-ms max scope]
                 :as rule}
                (assoc rule :max (inc (mod (:max rule) 8)))
                served (->> (play (limits/validated-rules [rule] {}) hits)
                            (remove (fn [[_ _ verdict]] (:retry-after verdict)))
                            (group-by (fn [[source]] (if (= :global scope) :global source))))]
            ;; a window starts at its first request: 2 `max` + 1 requests served hold a whole window
            (every? (fn [requests]
                      (every? (fn [part]
                                (<= window-ms (- (second (last part)) (second (first part)))))
                              (partition (inc (* 2 max)) 1 requests)))
                    (vals served)))))

(defspec
 a-source-does-not-count-against-another-test
 200
 (prop/for-all
  [rule rule hits hits]
  (let [rules (limits/validated-rules [(assoc rule :scope :source :max 5)] {})
        of-a #(filter (comp #{"a"} first) %)
        ;; the time of each request, kept when those of the others are taken out
        timed (rest
               (reductions (fn [[_ now] [source elapsed]] [source (+ now elapsed)]) [nil 0] hits))
        verdicts (fn [timed]
                   (->> timed
                        (reductions (fn [[state] [source now]]
                                      (let [[state verdict] (limits/hit state rules source {} now)]
                                        [state [source now verdict]]))
                                    [{} nil])
                        rest
                        (map second)))]
    (= (of-a (verdicts timed)) (verdicts (of-a timed))))))

(defspec a-delay-is-bounded-test
         200
         (prop/for-all [rule rule hits hits cap (gen/choose 0 5000)]
                       (every? (fn [[_ _ {:keys [delay-ms]}]] (<= 0 (or delay-ms 0) cap))
                               (play (limits/validated-rules [rule] {:max-delay-ms cap}) hits))))

(defspec
 a-challenged-request-is-not-counted-test
 200
 (prop/for-all
  [rule rule hits hits]
  (let [rules (limits/validated-rules [(assoc rule :max 1000 :window-ms 1000000)] {})
        state (reduce (fn [state [source]] (first (limits/hit state rules source {} 0))) {} hits)
        [state' _] (limits/hit state rules "a" {} 0)]
    (= (get-in state [:counters [(if (= :global (:scope rule)) :global "a") :rule] :count] 0)
       (get-in (limits/unhit state' rules "a" {})
               [:counters [(if (= :global (:scope rule)) :global "a") :rule] :count])))))

(defspec no-setting-takes-a-limit-below-one-test
         200
         (prop/for-all [rule
                        rule
                        factor
                        (gen/double* {:min 0
                                      :max 1000
                                      :NaN? false})]
                       (<= 1 (:max (first (limits/tune-rules [rule] factor {}))))))

(def ^:private byte-text (gen/fmap str (gen/choose 0 255)))
(def ^:private ip (gen/fmap #(str/join "." %) (gen/vector byte-text 4)))

(defspec
 the-source-is-never-an-internal-address-nor-one-the-client-wrote-test
 200
 (prop/for-all
  [forged
   (gen/vector ip 0 4)
   internal
   (gen/vector (gen/fmap #(str "10." %) (gen/fmap #(str/join "." %) (gen/vector byte-text 3))) 0 3)
   seen
   (gen/such-that (complement limits/private-address?) ip 50)]
  (= seen
     (limits/client-ip {:remote-addr "10.0.0.1"
                        :headers {"x-forwarded-for" (str/join ", "
                                                              (concat forged [seen] internal))}}))))

;; ---------------------------------------------------------------------------
;; Operation: counts, events, errors, vigie
;; ---------------------------------------------------------------------------

(defspec
 counts-stay-bounded-and-lose-nothing-test
 200
 (prop/for-all
  [names
   (gen/vector (gen/one-of [text (gen/fmap #(str/join (repeat % "a")) (gen/choose 250 400))]) 0 40)
   max
   (gen/choose 1 10)]
  (let [m (reduce #(counts/add %1 "2026-01-01" "view" %2 1 max) {} names)]
    (and (<= (count m) (inc max))
         (= (count names) (reduce + 0 (vals m)))
         (every? (fn [[_ _ name]] (<= (count name) 255)) (keys m))))))

(defspec only-a-domain-is-kept-of-a-referer-test
         200
         (prop/for-all
          [domain (gen/elements ["www.google.com" "linkedin.com" "Example.FR"]) more text]
          (contains? #{"google.com" "linkedin.com" nil}
                     (counts/referrer-domain (str "https://" domain "/" more) "example.fr"))))

(defspec a-text-of-the-page-is-escaped-test
         200
         (prop/for-all [name text]
                       (and (not (re-find #"[<>\"]" (stats-page/esc name)))
                            (let [page (fn [name]
                                         (stats-page/page {["2026-01-01" "view" name] 1} 30))
                                  tags #(count (re-seq #"<" %))]
                              (= (tags (page "a")) (tags (page name)))))))

(defspec the-period-is-bounded-test
         200
         (prop/for-all [days (gen/choose 0 99999) max (gen/choose 1 1000)]
                       (<= 1
                           (stats-page/days-asked (str "days=" days)
                                                  {:default 1
                                                   :max max})
                           max)))

(defspec what-a-request-writes-in-a-log-is-one-short-line-test
         200
         (prop/for-all [v text]
                       (let [short-line? (fn [s max]
                                           (and (<= (count s) max) (not (re-find #"[\r\n]" s))))]
                         (and (short-line? (events/one-line v) 200)
                              (short-line? (vigie/one-line v) vigie/max-body-chars)
                              (short-line? (js-errors/error-name (constantly "/a")
                                                                 {"page" "/a"
                                                                  "message" v})
                                           (+ 150 (count "/a — ")))))))

(defspec a-kind-without-threshold-never-alerts-test
         100
         (prop/for-all [times (gen/vector gen/nat 0 200)]
                       (let [st (reduce #(events/record {} %1 :honeypot %2) {} times)]
                         (not (events/alert? {} 1000 st :honeypot 0)))))

(defspec an-alert-names-no-source-test
         100
         (prop/for-all [sources
                        (gen/not-empty (gen/vector (gen/elements ["0a1b2c3d4e5f"
                                                                  "ffeeddccbbaa"
                                                                  "123456abcdef"])))]
                       (let [text (events/message {:honeypot {:max 1
                                                              :window-ms 60000}}
                                                  :honeypot
                                                  (map (fn [s]
                                                         {:source s
                                                          :detail "minute"})
                                                       sources))]
                         (not-any? #(str/includes? text %) sources))))

(defspec new-error-alerts-are-bounded-in-a-window-test
         100
         (prop/for-all
          [errors (gen/vector (gen/tuple (gen/fmap str gen/nat) (gen/choose 0 500)) 0 80)]
          (let [told (->> errors
                          (reductions (fn [[st now _] [error elapsed]]
                                        (let [now (+ now elapsed)
                                              [st alerts]
                                              (js-errors/step st error now 1000 false 1000 3)]
                                          [st now (when (some (comp #{:new} first) alerts) now)]))
                                      [js-errors/fresh 0 nil])
                          (keep peek))]
            (every? (fn [part] (<= 1000 (- (last part) (first part)))) (partition 4 1 told)))))

(defspec the-vigie-alerts-alternate-test
         100
         (prop/for-all [silences (gen/vector gen/boolean 0 50)]
                       (let [events (->> silences
                                         (reductions (fn [[st _] silent?] (vigie/step st silent?))
                                                     [{:alerted false} nil])
                                         (keep second))]
                         (= events (take (count events) (cycle [:down :up]))))))

(defspec a-report-out-of-the-schema-is-refused-test
         200
         (prop/for-all [field
                        (gen/such-that #(not (contains? csp-report/report-uri-fields %)) gen/string)
                        value
                        gen/small-integer]
                       (nil? (csp-report/reports {"csp-report" {"effective-directive" "img-src"
                                                                field value}}))))

(defspec what-is-kept-of-a-report-holds-no-free-text-test
         200
         (prop/for-all [uri text page text]
                       (every? (fn [{:keys [blocked page]}]
                                 (and (or (nil? blocked) (re-matches #"[a-z0-9.+:/-]+" blocked))
                                      (or (nil? page) (re-matches #"/[A-Za-z0-9._/-]*" page))))
                               (csp-report/reports
                                {"csp-report" {"effective-directive" "img-src"
                                               "blocked-uri" uri
                                               "document-uri" (str "https://example.fr/" page)}}))))

;; ---------------------------------------------------------------------------
;; Language
;; ---------------------------------------------------------------------------

(defspec a-malformed-accept-language-never-fails-test
         200
         (prop/for-all [header
                        (gen/one-of [text
                                     (gen/fmap #(str/join "," (map (fn [[l q]] (str l ";q=" q)) %))
                                               (gen/vector (gen/tuple (gen/elements
                                                                       ["fr" "en-US" "de" ""])
                                                                      text)))])
                        chosen
                        (gen/elements [nil :fr :de :nothing])]
                       (contains? langs (lang/preferred-lang chosen header langs :fr))))

(defspec a-page-has-one-address-per-language-test
         200
         (prop/for-all [path
                        (gen/fmap #(str "/" (str/join "/" %))
                                  (gen/vector (gen/elements ["fr" "EN" "about" "a.html"])))]
                       (let [versions (lang/lang-versions path langs)]
                         (and (= langs (set (keys versions)))
                              (every? (fn [[l p]]
                                        (and (= l (lang/path-lang p langs))
                                             (= versions (lang/lang-versions p langs))))
                                      versions)))))

(defspec a-redirection-goes-to-the-site-only-test
         200
         (prop/for-all [uri (gen/fmap #(str "/" %) text) query (gen/one-of [(gen/return nil) text])]
                       (let [location (get-in (http-lang/lang-redirect {:uri uri
                                                                        :query-string query}
                                                                       langs
                                                                       :fr)
                                              [:headers "Location"])]
                         (or (nil? location) (re-matches #"/(fr|en|pl)([/?][!-~]*)?" location)))))
