(ns auto-web.ops.health-test
  (:require
   [auto-web.ops.health :as sut]
   [clojure.test        :refer [deftest is]]))

(deftest report-test
  (is (= 200
         (:status (sut/report {:database :ok
                               :smtp :ok}))))
  (is (= 200
         (:status (sut/report {:database :ok
                               :smtp :not-configured})))
      "a service the environment does not have is not a failure")
  (is (= 503
         (:status (sut/report {:database :failed
                               :smtp :ok})))))

(deftest handler-test
  (let [r ((sut/handler {:database (constantly :ok)
                         :smtp (constantly :not-configured)})
           {})]
    (is (= 200 (:status r)))
    (is (= "{\"database\":\"ok\",\"smtp\":\"not configured\"}" (:body r))
        "states only: no host, no error")
    (is (= "no-store" (get-in r [:headers "Cache-Control"]))))
  (is (= 503 (:status ((sut/handler {:database (constantly :failed)}) {})))))

(deftest check-test
  (is (= :ok (sut/check "x" (fn [] 1))))
  (is (= :failed (sut/check "x" #(throw (ex-info "down" {})))))
  (is (= :failed (sut/reachable "x" "127.0.0.1" 1 200)) "nothing listens on port 1"))
