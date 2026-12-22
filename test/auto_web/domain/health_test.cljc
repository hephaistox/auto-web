(ns auto-web.domain.health-test
  (:require
   [auto-web.domain.health :as sut]
   [clojure.test           :refer [deftest is]]))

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
