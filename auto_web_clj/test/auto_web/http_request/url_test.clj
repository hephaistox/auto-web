(ns auto-web.http-request.url-test
  (:require
   [auto-web.http-request.url :as sut]
   [clojure.test              :refer [deftest is testing]]))

(deftest extract-tld-test
  (testing "Find existing tld"
    (is (= "com" (sut/extract-tld "hephaistox.com")))
    (is (= "fr" (sut/extract-tld "www.hephaistox.fr")))
    (is (= "uk" (sut/extract-tld "hephaistox.co.uk"))))
  (testing "Compatible with ports"
    (is (= "com" (sut/extract-tld "hephaistox.com:3000")))
    (is (nil? (sut/extract-tld "localhost:3000"))))
  (testing "No host" (is (nil? (sut/extract-tld nil)))))
