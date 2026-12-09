(ns auto-web.ops.js-errors-test
  (:require
   [auto-web.ops.js-errors :as sut]
   [clojure.string         :as str]
   [clojure.test           :refer [deftest is testing]]))

(def ^:private now 1764936000000)
(def ^:private hour (* 60 60 1000))

(defn- run
  "The alerts of each error of `errors`, reported in turn, each at its time: `[[t error] ...]`."
  ([errors] (run errors 50 (constantly false)))
  ([errors max counted]
   (second (reduce (fn [[st out] [t e]]
                     (let [[st' as] (sut/step st e t max (counted e))] [st' (into out as)]))
                   [sut/fresh []]
                   errors))))

(deftest a-new-error-is-told-once-a-day-test
  (is (= [[:new "/a — x"]] (run [[now "/a — x"] [(+ now 1000) "/a — x"]])) "the second is not new")
  (is (= [[:new "/a — x"] [:new "/a — y"]] (run [[now "/a — x"] [(+ now 1000) "/a — y"]])))
  (is (= [[:new "/a — x"] [:new "/a — x"]] (run [[now "/a — x"] [(+ now (* 24 hour)) "/a — x"]]))
      "again the next day")
  (is (= [] (run [[now "/a — x"]] 50 (constantly true)))
      "already counted today: the server restarted since"))

(deftest new-errors-alerts-are-bounded-test
  (is (= sut/max-new-per-hour (count (run (for [i (range 30)] [(+ now i) (str "/a — e" i)]))))))

(deftest many-errors-test
  (is (= [[:new "/a — x"] [:many 11]]
         (run (for [i (range 12)] [(+ now i) "/a — x"]) 10 (constantly false))))
  (testing "at most one an hour"
    (is (= 1
           (count (filter #(= :many (first %))
                          (run (for [i (range 40)] [(+ now (* i 60000)) "/a — x"])
                               10
                               (constantly false)))))))
  (testing "only the last hour counts"
    (is (empty? (filter #(= :many (first %))
                        (run (for [i (range 20)] [(+ now (* i 10 60000)) "/a — x"])
                             10
                             (constantly false)))))))

(deftest the-alert-says-nothing-of-the-visitor-test
  (let [[subject text]
        (sut/message [:new "/a — x is not defined"] "/a — x is not defined" 50 "example.fr")]
    (is (str/includes? subject "erreur JavaScript"))
    (is (str/includes? text "/a — x is not defined"))
    (is (str/ends-with? text "-- example.fr\n")))
  (is (str/includes? (second (sut/message [:many 51] "/a — x" 50 "example.fr")) "51 erreurs")))

(deftest robots-and-the-monitor-are-not-told-test
  (let [sent (atom [])
        w (sut/watcher {:alert! (fn [s t] (swap! sent conj [s t]))
                        :monitor? :monitor
                        :clock (constantly now)})]
    (sut/reported! w {:headers {"user-agent" "Mozilla/5.0 HeadlessChrome/131.0"}} "/a — robot")
    (sut/reported! w
                   {:monitor true
                    :headers {"user-agent" "Mozilla/5.0 Safari"}}
                   "/a — vigie")
    (sut/reported! w
                   {:headers {"user-agent" "Mozilla/5.0 (Macintosh) Safari/605.1.15"}}
                   "/a — boom")
    (Thread/sleep 200)
    (is (= 1 (count @sent)))
    (is (str/includes? (second (first @sent)) "/a — boom"))))

(deftest error-name-test
  (let [counted #(if (= "/a" %) % "(inconnu)")]
    (is (= "/a — x at line 3"
           (sut/error-name counted
                           {"page" "/a"
                            "message" "x\nat line 3"}))
        "on one line")
    (is (= "(inconnu) — boom"
           (sut/error-name counted
                           {"page" "/secret?user=me"
                            "message" "boom"})))))
