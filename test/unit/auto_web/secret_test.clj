(ns auto-web.secret-test
  (:require
   [auto-web.secret                 :as sut]
   [clojure.string                  :as str]
   [clojure.test                    :refer [are deftest is]]
   [clojure.test.check.clojure-test :refer [defspec]]
   [clojure.test.check.generators   :as gen]
   [clojure.test.check.properties   :as prop]))

(deftest same?-test
  (is (sut/same? "s3cret é" "s3cret é"))
  (are [given expected] (false? (sut/same? given expected))
   "s3cre"    "s3cret"
   "s3cret "  "s3cret"
   nil        "s3cret"
   ["s3cret"] "s3cret"))

(deftest without-a-secret-nothing-opens-test
  (are [given expected] (false? (sut/same? given expected))
   nil      nil
   ""       ""
   " "      " "
   "\u001c" "\u001c"
   "x"      nil
   ""       nil))

(defspec only-the-secret-opens-test
         2000
         (prop/for-all [given gen/string expected gen/string]
                       (and (= (and (= given expected) (not (str/blank? expected)))
                               (sut/same? given expected))
                            (= (not (str/blank? expected)) (sut/same? expected expected)))))
