(ns auto-web.middleware.rate-limits-test
  (:require
   [auto-web.middleware.rate-limits :as sut]
   [clojure.string                  :as str]
   [clojure.test                    :refer [deftest is testing]])
  (:import (java.security MessageDigest)))

(defn- ok
  [_]
  {:status 200
   :body "ok"})

(defn- harness
  "A middleware over `rules` with a clock and a sleep under the test's control."
  [rules & [opts]]
  (let [now (atom 1000000)
        slept (atom [])
        refusals (atom [])
        h (sut/wrap-rate-limits ok
                                rules
                                (merge {:clock #(deref now)
                                        :sleep #(swap! slept conj %)
                                        :on-refusal #(swap! refusals conj %)
                                        :difficulty 8}
                                       opts))]
    {:h h
     :now now
     :slept slept
     :refusals refusals}))

(defn- req
  ([ip] (req ip {}))
  ([ip headers]
   {:request-method :get
    :uri "/x"
    :remote-addr ip
    :headers headers}))

(deftest refusal-past-the-limit-with-retry-after-test
  (let [{:keys [h now refusals]} (harness [{:name :minute
                                            :window-ms 60000
                                            :max 10}])]
    (dotimes [_ 10] (is (= 200 (:status (h (req "203.0.113.1"))))))
    (let [r (h (req "203.0.113.1"))]
      (is (= 429 (:status r)))
      (is (= "60" (get-in r [:headers "Retry-After"]))))
    (is (= :minute (:rule (first @refusals))))
    (is (re-matches #"[0-9a-f]{16}" (:source (first @refusals))) "the source is a fingerprint")
    (testing "another source is not affected" (is (= 200 (:status (h (req "203.0.113.2"))))))
    (testing "the window over, the source is served again"
      (swap! now + 60000)
      (is (= 200 (:status (h (req "203.0.113.1"))))))))

(deftest slowed-down-past-80-percent-test
  (let [{:keys [h slept]} (harness [{:name :minute
                                     :window-ms 60000
                                     :max 100
                                     :proof-from 1000}])]
    (dotimes [_ 80] (h (req "203.0.113.3")))
    (is (empty? @slept) "up to 80 %, no delay")
    (dotimes [_ 20] (h (req "203.0.113.3")))
    (is (= 20 (count @slept)))
    (is (apply < @slept) "the delay grows with the requests")
    (is (<= (last @slept) sut/max-delay-ms))))

(deftest several-windows-test
  (let [{:keys [h now]} (harness [{:name :second
                                   :window-ms 1000
                                   :max 3}
                                  {:name :hour
                                   :window-ms 3600000
                                   :max 5}])]
    (dotimes [_ 3] (h (req "203.0.113.4")))
    (is (= 429 (:status (h (req "203.0.113.4")))) "the second's limit")
    (swap! now + 1000)
    (dotimes [_ 2] (h (req "203.0.113.4")))
    (let [r (h (req "203.0.113.4"))]
      (is (= 429 (:status r)) "then the hour's")
      (is (< 3000 (parse-long (get-in r [:headers "Retry-After"])))))))

(deftest global-capacity-test
  (let [{:keys [h refusals]} (harness [{:name :contact-all
                                        :scope :global
                                        :window-ms 60000
                                        :max 3
                                        :match #(= "/contact" (:uri %))}])]
    (doseq [ip ["198.51.100.1" "198.51.100.2" "198.51.100.3"]]
      (is (= 200 (:status (h (assoc (req ip) :uri "/contact"))))))
    (is (= 429 (:status (h (assoc (req "198.51.100.4") :uri "/contact"))))
        "a new source, but the entry point is full")
    (is (:global (first @refusals)))
    (is (= 200 (:status (h (req "198.51.100.4")))) "only that entry point")))

(defn- solve
  [challenge difficulty]
  (first (for [n (range)
               :let [d (.digest (MessageDigest/getInstance "SHA-256")
                                (.getBytes (str challenge ":" n) "UTF-8"))
                     bits (loop [i 0
                                 z 0]
                            (let [v (bit-and 0xff (aget d i))]
                              (if (zero? v)
                                (recur (inc i) (+ z 8))
                                (+ z (- (Integer/numberOfLeadingZeros v) 24)))))]
               :when (<= difficulty bits)]
           (str challenge ":" n))))

(deftest proof-of-work-past-90-percent-test
  (let [{:keys [h slept]} (harness [{:name :minute
                                     :window-ms 60000
                                     :max 30}])
        capable {"x-proof-capable" "1"}]
    (dotimes [_ 27] (h (req "203.0.113.5" capable)))
    (let [r (h (req "203.0.113.5" capable))
          [_ c d] (re-find #"\"challenge\":\"([^\"]+)\",\"difficulty\":(\d+)" (:body r))]
      (is (= 428 (:status r)) "a client that can compute is asked a proof")
      (let [proof (solve c (parse-long d))]
        (is (= 200 (:status (h (req "203.0.113.5" (assoc capable "x-proof" proof)))))
            "a right proof is served")
        (is (= 428 (:status (h (req "203.0.113.5" (assoc capable "x-proof" proof))))) "not twice")))
    (testing "a wrong or forged proof is not accepted"
      (let [{:keys [h]} (harness [{:name :minute
                                   :window-ms 60000
                                   :max 20}])]
        (dotimes [_ 18] (h (req "203.0.113.6" capable)))
        (is (= 428 (:status (h (req "203.0.113.6" (assoc capable "x-proof" "1.ab.cd:1"))))))))
    (testing "a client that cannot compute is delayed, not refused before its limit"
      (let [{:keys [h slept]} (harness [{:name :minute
                                         :window-ms 60000
                                         :max 20}])]
        (dotimes [_ 19] (h (req "203.0.113.7")))
        (is (= 200 (:status (h (req "203.0.113.7")))))
        (is (<= sut/max-delay-ms (last @slept)))))
    (is (seq @slept))))

(deftest source-from-the-proxy-test
  (testing "the last public address of X-Forwarded-For, never one the client wrote first"
    (is (= "203.0.113.9"
           (sut/client-ip {:remote-addr "10.0.0.2"
                           :headers {"x-forwarded-for" "1.2.3.4, 203.0.113.9, 10.1.1.1"}}))))
  (is (= "10.0.0.2" (sut/client-ip {:remote-addr "10.0.0.2"})))
  (testing "an IPv6 subscriber is one source for its whole /64"
    (is (= (sut/source-key "2001:db8:1:2::1") (sut/source-key "2001:db8:1:2:ffff::9")))
    (is (not= (sut/source-key "2001:db8:1:2::1") (sut/source-key "2001:db8:1:3::1"))))
  (is (not (str/includes? (sut/source-key "203.0.113.9") "203")) "the address is never kept"))

(deftest counts-are-forgotten-with-their-window-test
  (let [rules (sut/normalize [{:name :minute
                               :window-ms 60000
                               :max 5}])
        [st _] (sut/hit {} rules "s" {} 0)]
    (is (seq (:counters st)))
    (is (empty? (:counters (sut/sweep st rules 60000))))))

(deftest counts-survive-a-rebuilt-handler-test
  (let [limiter (sut/rate-limiter [{:name :minute
                                    :window-ms 60000
                                    :max 2}])]
    (dotimes [_ 2] ((limiter ok) (req "203.0.113.10")))
    (is (= 429 (:status ((limiter ok) (req "203.0.113.10"))))
        "a handler built again shares the counts")))

(deftest a-challenge-does-not-use-up-the-limit-test
  (let [{:keys [h]} (harness [{:name :contact
                               :window-ms 6000
                               :max 2}])
        capable {"x-proof-capable" "1"}]
    (is (= 200 (:status (h (req "203.0.113.11" capable)))))
    (let [r (h (req "203.0.113.11" capable))
          [_ c d] (re-find #"\"challenge\":\"([^\"]+)\",\"difficulty\":(\d+)" (:body r))]
      (is (= 428 (:status r)))
      (is (= 200
             (:status (h (req "203.0.113.11" (assoc capable "x-proof" (solve c (parse-long d)))))))
          "the request sent again with its proof is served: the challenge was not counted"))
    (is (= 429 (:status (h (req "203.0.113.11" capable)))) "then the limit holds")))

(deftest fingerprint-test
  (let [req {:remote-addr "203.0.113.9"
             :headers {"user-agent" "Firefox"
                       "accept-language" "fr"}}]
    (is (= "203.0.113.9|Firefox|fr" (sut/fingerprint req)))
    (is (not= (sut/fingerprint req)
              (sut/fingerprint (assoc-in req [:headers "user-agent"] "Chrome")))
        "two browsers behind one address are two callers")))

(deftest socle-rules-test
  (is (= [100 1500 15000 100000] (map :max sut/address-rules)))
  (is (= [20 300 3000 20000] (map :max sut/fingerprint-rules))))

(deftest tune-rules-test
  (let [rules [{:name :a
                :window-ms 1000
                :max 3}
               {:name :b
                :window-ms 6000
                :max 2}]]
    (is (= rules (sut/tune-rules rules 1.0 {})) "by default, the values of the code")
    (testing "a factor multiplies every limit"
      (is (= [300 200] (map :max (sut/tune-rules rules 100.0 {})))))
    (testing "an override changes one rule"
      (is (= [{:name :a
               :window-ms 1000
               :max 3}
              {:name :b
               :window-ms 60000
               :max 5}]
             (sut/tune-rules rules
                             1.0
                             {:b {:max 5
                                  :window-ms 60000
                                  :match :ignored}}))))
    (is (= [1 1] (map :max (sut/tune-rules rules 0.0001 {}))) "never below one")))
