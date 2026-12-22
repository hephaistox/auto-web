(ns auto-web.domain.vigie-test
  (:require
   [auto-web.domain.vigie :as sut]
   [clojure.test          :refer [deftest is]]))

(deftest one-alert-when-it-falls-silent-one-when-it-is-back-test
  (is (= [nil :down nil nil :up nil]
         (->> [false true true true false false]
              (reductions (fn [[st _] silent?] (sut/step st silent?)) [{:alerted false} nil])
              rest
              (map second)))))
