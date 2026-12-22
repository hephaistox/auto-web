(ns auto-web.domain.limits-test
  (:require
   [auto-web.domain.limits :as sut]
   [clojure.test           :refer [deftest is testing]]))

(deftest counts-are-forgotten-with-their-window-test
  (let [rules (sut/normalize [{:name :minute
                               :window-ms 60000
                               :max 5}])
        [st _] (sut/hit {} rules "s" {} 0)]
    (is (seq (:counters st)))
    (is (empty? (:counters (sut/sweep st rules 60000))))))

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
