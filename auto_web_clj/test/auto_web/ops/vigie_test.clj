(ns auto-web.ops.vigie-test
  (:require
   [auto-web.ops.vigie :as sut]
   [clojure.string     :as str]
   [clojure.test       :refer [deftest is]]))

(deftest one-alert-when-it-falls-silent-one-when-it-is-back-test
  (is (= [nil :down nil nil :up nil]
         (->> [false true true true false false]
              (reductions (fn [[st _] silent?] (sut/step st silent?)) [{:alerted false} nil])
              rest
              (map second)))))

(deftest the-token-alone-says-it-is-the-vigie-test
  (is (sut/vigie-request? {:headers {"x-vigie-token" "t0ken"}} "t0ken"))
  (is (not (sut/vigie-request? {:headers {"x-vigie-token" "wrong"}} "t0ken")))
  (is (not (sut/vigie-request? {:headers {"user-agent" "hephaistox-vigie/1 (monitor)"}} "t0ken")))
  (is (not (sut/vigie-request? {:headers {"x-vigie-token" "t0ken"}} nil)) "no token set, no vigie"))

(deftest the-heartbeat-is-kept-with-the-token-only-test
  (let [last-beat (atom {:at nil
                         :body nil})
        invalid (atom 0)
        h (sut/heartbeat-handler {:token (constantly "t0ken")
                                  :clock (constantly 1000000)
                                  :last-beat last-beat
                                  :on-invalid (fn [_] (swap! invalid inc))})
        beat (fn [token body]
               (h {:headers {"x-vigie-token" token}
                   :body (java.io.ByteArrayInputStream. (.getBytes ^String body "UTF-8"))}))]
    (is (= 404 (:status (beat "wrong" "ok 1"))))
    (is (= 1 @invalid))
    (is (nil? (:at @last-beat)))
    (is (= 204 (:status (beat "t0ken" "ok 1000\n30/30 \tsondes ok"))))
    (is (= {:at 1000000
            :body "ok 1000 30/30 sondes ok"}
           @last-beat)
        "kept on one line")))

(deftest silence-past-the-delay-alerts-once-test
  (let [sent (atom [])
        minute 60000
        last-beat (atom {:at 0
                         :body "ok 0 30/30"})
        opts {:last-beat last-beat
              :state (atom {:alerted false})
              :silence-ms (* 5 minute)
              :alert! (fn [s t] (swap! sent conj [s t]))
              :signature "example.fr"}]
    (sut/check! (* 5 minute) opts)
    (is (empty? @sent) "5 minutes: still within the delay")
    (sut/check! (inc (* 5 minute)) opts)
    (sut/check! (* 9 minute) opts)
    (is (= 1 (count @sent)) "one alert, not one a minute")
    (is (str/includes? (second (first @sent)) "« ok 0 30/30 »") "the last heartbeat is quoted")
    (reset! last-beat {:at (* 10 minute)
                       :body "ok 600"})
    (sut/check! (* 10 minute) opts)
    (is (= 2 (count @sent)))
    (is (str/starts-with? (ffirst (rest @sent)) "La vigie donne de nouveau"))))

(deftest silence-since-start-alerts-test
  (let [sent (atom [])
        minute 60000
        opts {:last-beat (atom {:at nil
                                :body nil})
              :state (atom {:alerted false})
              :silence-ms (* 5 minute)
              :alert! (fn [s t] (swap! sent conj [s t]))
              :signature "example.fr"}]
    (is (nil? (sut/check! (* 100 minute) opts)) "the first check starts the count")
    (is (nil? (sut/check! (* 105 minute) opts)))
    (is (= :down (sut/check! (inc (* 105 minute)) opts)) "never heard since the start: alerted")
    (is (str/includes? (second (first @sent)) "dernier : aucun"))))

(deftest the-vigie-goes-apart-test
  (let [h (sut/wrap-vigie-apart identity
                                {:vigie? #(= "v" (:who %))
                                 :vigie-limits (fn [h] #(assoc (h %) :lane :vigie))
                                 :others-limits (fn [h] #(assoc (h %) :lane :others))
                                 :marker :monitor})]
    (is (= {:who "v"
            :monitor true
            :lane :vigie}
           (h {:who "v"})))
    (is (= {:who "x"
            :lane :others}
           (h {:who "x"})))))

(deftest without-the-token-the-site-answers-not-found-test
  (is (= {:status 404
          :body "introuvable"}
         ((sut/heartbeat-handler {:token (constantly "t0ken")
                                  :clock (constantly 0)
                                  :last-beat (atom {})
                                  :not-found (fn [_]
                                               {:status 404
                                                :body "introuvable"})})
          {:headers {}}))))
