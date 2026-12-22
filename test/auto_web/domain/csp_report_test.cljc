(ns auto-web.domain.csp-report-test
  (:require
   [auto-web.domain.csp-report :as sut]
   [clojure.test               :refer [deftest is]]))

(deftest a-violation-is-read-in-both-formats-test
  (let [violation {:directive "script-src-elem"
                   :blocked "inline"
                   :page "/fr/index.html"}]
    (is (= [violation]
           (sut/reports {"csp-report" {"document-uri" "https://hephaistox.fr/fr/index.html?a=1"
                                       "effective-directive" "script-src-elem"
                                       "blocked-uri" "inline"}})))
    (is (= [violation]
           (sut/reports [{"type" "csp-violation"
                          "body" {"documentURL" "https://hephaistox.fr/fr/index.html"
                                  "effectiveDirective" "script-src-elem"
                                  "blockedURL" "inline"}}])))))

(deftest a-body-out-of-the-schema-is-no-report-test
  (is (nil? (sut/reports nil)))
  (is (nil? (sut/reports {"csp-report" {"effective-directive" "img-src"
                                        "extra" 1}})))
  (is (not (sut/other-reports-only? {"type" "deprecation"})))
  (is (sut/other-reports-only? [{"type" "deprecation"
                                 "body" {"id" "x"}}])))
