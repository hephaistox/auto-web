(ns auto-web.ops.js-errors-test
  (:require
   [auto-web.domain.js-errors :as js-errors]
   [auto-web.ops.js-errors    :as sut]
   [clojure.string            :as str]
   [clojure.test              :refer [deftest is]]))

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

(deftest the-window-and-the-cap-are-settings-test
  (let [w (sut/watcher {:max-new-per-hour (constantly 2)
                        :window-ms (constantly 1000)
                        :clock (constantly now)})]
    (is (= 2 ((:max-new w))))
    (is (= 1000 ((:window w)))))
  (is (= js-errors/window-ms ((:window (sut/watcher {})))) "by default, an hour")
  (let [alerts (fn [errors]
                 (second (reduce (fn [[st out] [t e]]
                                   (let [[st' as] (js-errors/step st e t 1 false 1000 2)]
                                     [st' (into out as)]))
                                 [js-errors/fresh []]
                                 errors)))]
    (is (= 2
           (count (filter #(= :new (first %))
                          (alerts (for [i (range 5)] [(+ now i) (str "/a — e" i)])))))
        "2 « new error » alerts at most in the window")
    (is (= 3
           (count (filter #(= :many (first %))
                          (alerts (for [i (range 6)] [(+ now (* i 600)) "/a — x"])))))
        "errors every 0.6 s, a window of a second: an alert at 0.6, 1.8 and 3 s")))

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
