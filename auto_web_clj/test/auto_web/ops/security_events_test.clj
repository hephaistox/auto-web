(ns auto-web.ops.security-events-test
  (:require
   [auto-web.ops.security-events :as sut]
   [clojure.test                 :refer [deftest is testing]]))

(defn- eventually
  "`(pred)` once it holds, or after 5 s: an alert goes on its own thread, whose start may be late on a busy
  machine."
  [pred]
  (loop [waited 0]
    (cond
      (pred) true
      (<= 5000 waited) false
      :else (do (Thread/sleep 20) (recur (+ waited 20))))))

(def ^:private thresholds
  {:honeypot {:max 20
              :window-ms (* 10 60 1000)}
   :rate-limit {:max 200
                :window-ms (* 10 60 1000)}})

(deftest the-source-is-never-logged-in-clear-test
  (let [t (sut/tracker {:thresholds thresholds})
        h (sut/source-hash t "203.0.113.7")]
    (is (re-matches #"[0-9a-f]{12}" h))
    (is (= h (sut/source-hash t "203.0.113.7")) "the same source, the same hash, within a run")
    (is (not= h (sut/source-hash t "203.0.113.8")))
    (is (not= h (sut/source-hash (sut/tracker {:thresholds thresholds}) "203.0.113.7"))
        "another tracker, another salt")))

(deftest alert-past-the-threshold-once-an-hour-test
  (let [every sut/default-alert-every-ms
        st (reduce #(sut/record thresholds %1 :honeypot %2) {} (range 20))]
    (is (not (sut/alert? thresholds every st :honeypot 20)) "at the threshold, no alert")
    (let [st (sut/record thresholds st :honeypot 20)]
      (is (sut/alert? thresholds every st :honeypot 20) "past it, an alert")
      (is (not (sut/alert? thresholds every (assoc-in st [:alerted :honeypot] 20) :honeypot 1020))
          "not twice within the hour")
      (testing "events older than the window no longer count"
        (is (= 1
               (count (get-in (sut/record thresholds st :honeypot (+ 600000 30))
                              [:events :honeypot]))))))))

(deftest the-alert-says-the-rule-and-the-concentration-test
  (let [events (concat (repeat 180
                               {:source "aaa"
                                :detail "minute"})
                       (repeat 15
                               {:source "bbb"
                                :detail "ping"})
                       (for [i (range 6)]
                         {:source (str "s" i)
                          :detail "health-global (global)"}))
        text (sut/message thresholds :rate-limit events)]
    (is (re-find #"^201 événements de sécurité « rate-limit » en 10 minutes \(seuil : 200\)" text))
    (is (re-find #"minute : 180" text))
    (is (re-find #"health-global \(global\) : 6" text))
    (is (re-find #"180 des 201 d'une même source ; les 21 autres réparties sur 7 source\(s\)" text))
    (is (not (re-find #"aaa|bbb|s0" text)) "no source named, not even by its hash"))
  (is (re-find #"toutes d'une même source"
               (sut/message thresholds :honeypot [{:source "x"} {:source "x"}]))))

(deftest event-counts-and-alerts-once-test
  (let [alerts (atom [])
        t (sut/tracker {:thresholds thresholds
                        :clock (constantly 1000)
                        :alert! (fn [s text] (swap! alerts conj [s text]))})]
    (dotimes [_ 25]
      (sut/event! t
                  :honeypot
                  {:remote-addr "10.0.0.1"
                   :uri "/contact"}
                  "contact"))
    (is (= 25 (sut/event-count t :honeypot)))
    (is (eventually #(seq @alerts)))
    (Thread/sleep 100)
    (is (= 1 (count @alerts)) "one alert only")
    (is (= "Alerte de sécurité : honeypot" (ffirst @alerts)))))

(deftest oversized-requests-are-events-test
  (let [t (sut/tracker {:thresholds {:oversized-request {:max 50
                                                         :window-ms 60000}}})
        h (sut/wrap-security-events (fn [_] {:status 431}) t)]
    (h {:remote-addr "10.0.0.2"
        :uri "/"})
    (is (= 1 (sut/event-count t :oversized-request)))))

(deftest the-source-is-the-one-the-proxy-saw-test
  (let [tracker (sut/tracker {:thresholds {:honeypot {:max 100
                                                      :window-ms 60000}}})
        sources #(map :source (get-in @(:state tracker) [:events :honeypot]))
        event (fn [forwarded]
                (sut/event! tracker
                            :honeypot
                            {:request-method :post
                             :uri "/contact"
                             :remote-addr "10.0.0.1"
                             :headers {"x-forwarded-for" forwarded}}))]
    (event "1.1.1.1, 203.0.113.9")
    (event "2.2.2.2, 203.0.113.9")
    (event "1.1.1.1, 203.0.113.10")
    (let [[a b c] (sources)]
      (is (= a b) "an address the client writes first does not change the source")
      (is (not= a c)))
    (is (= ["POST /contact"]
           (distinct (map :entry (get-in @(:state tracker) [:events :honeypot])))))))

(deftest the-alert-names-the-entry-point-without-a-rule-test
  (let [thresholds {:honeypot {:max 1
                               :window-ms 60000}}
        st (reduce (fn [st [t source]]
                     (sut/record thresholds st :honeypot t source nil "POST /contact"))
                   {}
                   [[1 "a"] [2 "b"]])
        text (sut/message thresholds :honeypot (get-in st [:events :honeypot]))]
    (is (re-find #"POST /contact : 2" text))
    (is (not (re-find #"sans précision" text)))))

(deftest the-signed-in-user-and-the-event-hook-test
  (let [seen (atom [])
        t (sut/tracker {:thresholds thresholds
                        :user-fn :user-id
                        :on-event! (fn [kind req] (swap! seen conj [kind (:uri req)]))})]
    (sut/event! t
                :honeypot
                {:remote-addr "10.0.0.1"
                 :uri "/contact"
                 :user-id "u-42"})
    (is (= [[:honeypot "/contact"]] @seen) "the hook is called with the kind and the request")
    (is (= 1 (sut/event-count t :honeypot))))
  (let [t (sut/tracker {:thresholds thresholds
                        :on-event! (fn [_ _] (throw (ex-info "storage down" {})))})]
    (sut/event! t :honeypot {:uri "/"})
    (is (= 1 (sut/event-count t :honeypot)) "a failing hook never loses the event")))

(deftest a-kind-without-threshold-is-counted-never-alerted-test
  (let [alerts (atom 0)
        t (sut/tracker {:thresholds thresholds
                        :clock (constantly 1000)
                        :alert! (fn [_ _] (swap! alerts inc))})]
    (dotimes [_ 50] (sut/event! t :rejected-request {:uri "/"}))
    (Thread/sleep 100)
    (is (= 50 (sut/event-count t :rejected-request)))
    (is (zero? @alerts))))

(deftest generic-refusals-are-events-test
  (let [t (sut/tracker {:thresholds {}})
        respond (fn [status]
                  ((sut/wrap-security-events (fn [_] {:status status})
                                             t
                                             (merge sut/default-refusals sut/generic-refusals))
                   {:uri "/"}))]
    (run! respond [400 401 403 404 200])
    (is (= [1 1 1]
           (map #(sut/event-count t %) [:rejected-request :authentication-failure :access-refused]))
        "400, 401 and 403 when the site asks; a 404 or a 200 is no event"))
  (let [t (sut/tracker {:thresholds {}})]
    ((sut/wrap-security-events (fn [_] {:status 403}) t) {:uri "/"})
    (is (zero? (sut/event-count t :access-refused)) "by default, only the oversized requests")))
