(ns auto-web.middleware.rate-limits-properties-test
  "What holds whatever the source, the delay or the proof (socle:REQ-STR-001)."
  (:require
   [auto-web.middleware.rate-limits :as sut]
   [clojure.string                  :as str]
   [clojure.test.check.clojure-test :refer [defspec]]
   [clojure.test.check.generators   :as gen]
   [clojure.test.check.properties   :as prop])
  (:import (java.security MessageDigest)))

(def ^:private salt (byte-array 32))

(defspec a-source-is-kept-as-a-hash-only-test
         200
         (prop/for-all [source gen/string]
                       (re-matches #"[0-9a-f]{16}" (sut/source-key salt source))))

(defspec a-subscriber-is-its-64-network-test
         200
         (let [group (gen/fmap #(format "%x" %) (gen/choose 0 65535))]
           (prop/for-all
            [network (gen/vector group 4) a (gen/vector group 4) b (gen/vector group 4)]
            (let [k #(sut/source-key salt (str/join ":" (concat network %)))] (= (k a) (k b))))))

(defspec limiters-in-a-row-delay-by-the-longest-test
         200
         (prop/for-all
          [delays (gen/vector (gen/choose 0 3000))]
          (let [slept (atom 0)]
            (reduce (fn [request ms] (sut/delayed request ms #(swap! slept + %))) {} delays)
            (= @slept (reduce max 0 delays)))))

(defn- solve
  "A proof of `challenge` with 4 zero bits."
  [challenge]
  (->> (range)
       (map #(str challenge ":" %))
       (some (fn [proof]
               (let [d (.digest (MessageDigest/getInstance "SHA-256")
                                (.getBytes ^String proof "UTF-8"))]
                 (when (zero? (bit-and 0xf0 (aget d 0))) proof))))))

(defspec a-proof-answers-its-challenge-only-while-it-lives-test
         60
         (prop/for-all [secret
                        (gen/fmap byte-array (gen/vector gen/byte 1 40))
                        now
                        (gen/choose 0 1000000)
                        lifetime
                        (gen/choose 1 10000)
                        i
                        gen/nat]
                       (let [proof (solve (sut/challenge secret now lifetime))
                             ;; any character of the challenge changed: it is no longer signed
                             at (mod i (str/index-of proof ":"))
                             forged (str (subs proof 0 at)
                                         (if (= \0 (nth proof at)) \1 \0)
                                         (subs proof (inc at)))]
                         (and (sut/valid-proof? secret 4 proof now)
                              (not (sut/valid-proof? secret 4 proof (+ now lifetime)))
                              (not (sut/valid-proof? secret 0 forged now))
                              (not (sut/valid-proof? (byte-array [1 2 3]) 4 proof now))))))

(defspec a-proof-is-accepted-once-test
         20
         (prop/for-all
          [again (gen/choose 1 5)]
          (let [h (sut/wrap-rate-limits (constantly {:status 200})
                                        [{:name :minute
                                          :window-ms 60000
                                          :max 1000
                                          :slow-from 0
                                          :proof-from 0}]
                                        {:clock (constantly 1000)
                                         :sleep (fn [_])
                                         :difficulty 4})
                req #(h {:remote-addr "203.0.113.1"
                         :headers (cond-> {"x-proof-capable" "1"}
                                    % (assoc "x-proof" %))})
                proof (solve (second (re-find #"\"challenge\":\"([^\"]+)" (:body (req nil)))))]
            (= (cons 200 (repeat again 428)) (map (comp :status req) (repeat (inc again) proof))))))
