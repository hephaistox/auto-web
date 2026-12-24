(ns auto-web.construction-test
  "An invalid parameter is refused when the object is made, not at its first use (socle:REQ-BIB-005)."
  (:require
   [auto-web.http-request.preferences :as preferences]
   [auto-web.middleware               :as middleware]
   [auto-web.middleware.rate-limits   :as rate-limits]
   [auto-web.ops.csp-report           :as csp-report]
   [auto-web.ops.health               :as health]
   [auto-web.ops.js-errors            :as js-errors]
   [auto-web.ops.security-events      :as security-events]
   [auto-web.ops.stats                :as stats]
   [auto-web.ops.stats-view           :as stats-view]
   [auto-web.ops.vigie                :as vigie]
   [clojure.test                      :refer [are deftest is]]))

(def ^:private rule
  {:name :minute
   :window-ms 60000
   :max 10})

(deftest an-invalid-parameter-is-refused-at-construction-test
  (are [make] (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid|out of order" make)
   (rate-limits/rate-limiter [(assoc rule :max 0)])
   (rate-limits/rate-limiter [(dissoc rule :window-ms)])
   (rate-limits/rate-limiter [rule rule])
   (rate-limits/rate-limiter [(assoc rule :scope :everyone)])
   (rate-limits/rate-limiter [(assoc rule :slow-from 9 :proof-from 5)])
   (rate-limits/rate-limiter [rule] {:clock 12})
   (rate-limits/rate-limiter [rule] {:slow-ratio -1})
   (rate-limits/rate-limiter [rule] {:secret "s3cret"})
   (security-events/tracker {:thresholds {:honeypot 20}})
   (security-events/tracker {:alert! "me@example.fr"})
   (security-events/wrap-security-events identity {})
   (js-errors/watcher {:max-per-hour 50})
   (vigie/heartbeat-handler {:token "t0ken"
                             :clock (constantly 0)
                             :last-beat (atom {})})
   (vigie/heartbeat-handler {:token (constantly "t0ken")
                             :clock (constantly 0)
                             :last-beat {}})
   (vigie/wrap-vigie-apart identity {:vigie? :vigie})
   (stats/wrap-stats identity nil (constantly false))
   (stats-view/handler {:counts (constantly {})})
   (stats-view/handler {:password (constantly "p")
                        :counts (constantly {})
                        :realm "a\"\r\nX: 1"})
   (csp-report/handler {})
   (health/handler {:database "ok"})
   (middleware/wrap-lang-in-path identity {:default-lang "fr"})
   (preferences/handler {})
   (preferences/handler {:langs []
                         :default-lang :fr})
   (preferences/handler {:langs ["fr"]
                         :default-lang :fr})
   (preferences/handler {:langs [:fr :en]
                         :default-lang :de})
   (preferences/handler {:langs [:fr]
                         :default-lang :fr
                         :invalid "refused"})))

(deftest a-refusal-names-the-parameter-test
  (is (= {:default-lang [":default-lang should be one of :langs"]}
         (try (preferences/handler {:langs [:fr :en]
                                    :default-lang :de})
              (catch clojure.lang.ExceptionInfo e (:error (ex-data e)))))))

(deftest a-refusal-never-carries-a-secret-test
  (let [data (fn [make] (try (make) nil (catch clojure.lang.ExceptionInfo e (pr-str (ex-data e)))))]
    (is (not (re-find #"s3cret"
                      (data #(rate-limits/rate-limiter [rule]
                                                       {:secret "s3cret"
                                                        :clock 12})))))
    (is (not (re-find #"s3cret" (data #(rate-limits/rate-limiter [rule] {:secret "s3cret"})))))))
