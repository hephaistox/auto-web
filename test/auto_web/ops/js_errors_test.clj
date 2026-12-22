(ns auto-web.ops.js-errors-test
  (:require
   [auto-web.ops.js-errors :as sut]
   [auto-web.ops.stats     :as stats]
   [clojure.string         :as str]
   [clojure.test           :refer [deftest is testing]]))

(def ^:private now 1764936000000)

(defn- eventually
  "`(pred)` once it holds, or after 5 s: an alert goes on its own thread, whose start may be late on a busy
  machine."
  [pred]
  (loop [waited 0]
    (cond
      (pred) true
      (<= 5000 waited) false
      :else (do (Thread/sleep 20) (recur (+ waited 20))))))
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

(deftest a-full-memory-tells-no-new-error-test
  (let [full {:seen (into #{} (for [i (range stats/max-names)] [(stats/day now) (str "/a — e" i)]))
              :times []
              :new-times []
              :alerted nil}
        [st alerts] (sut/step full "/b — x" now 50 false)]
    (is (= [] alerts)
        "beyond the memory of the day, an error is not told new: it could be told again")
    (is (= (:seen full) (:seen st)) "and it is not remembered")))

(deftest the-window-and-the-cap-are-settings-test
  (let [w (sut/watcher {:max-new-per-hour (constantly 2)
                        :window-ms (constantly 1000)
                        :clock (constantly now)})]
    (is (= 2 ((:max-new w))))
    (is (= 1000 ((:window w)))))
  (is (= sut/window-ms ((:window (sut/watcher {})))) "by default, an hour")
  (let [alerts (fn [errors]
                 (second (reduce (fn [[st out] [t e]]
                                   (let [[st' as] (sut/step st e t 1 false 1000 2)]
                                     [st' (into out as)]))
                                 [sut/fresh []]
                                 errors)))]
    (is (= 2
           (count (filter #(= :new (first %))
                          (alerts (for [i (range 5)] [(+ now i) (str "/a — e" i)])))))
        "2 « new error » alerts at most in the window")
    (is (= 3
           (count (filter #(= :many (first %))
                          (alerts (for [i (range 6)] [(+ now (* i 600)) "/a — x"])))))
        "errors every 0.6 s, a window of a second: an alert at 0.6, 1.8 and 3 s")))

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
    (is (eventually #(seq @sent)))
    (Thread/sleep 100)
    (is (= 1 (count @sent)) "the visitor's error only")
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
