(ns auto-web.http-request.lang-test
  (:require
   [auto-web.http-request.lang :as sut]
   [clojure.test               :refer [deftest is]]))

(deftest cookies-lang-test
  (is (nil? (sut/cookies-lang {})) "no lang returns nil")
  (is (nil? (sut/cookies-lang {})) "null")
  (is (sut/cookies-lang {:cookies {"lang" {:value ":pl"}}})))

(deftest tld-lang-test
  (is (= "fr" (sut/tld-lang {:headers {"host" "hephaistox.fr"}})) "the host's tld")
  (is (= "com" (sut/tld-lang {:headers {"host" "hephaistox.com:8080"}})) "with a port")
  (is (nil? (sut/tld-lang {:headers {"host" "localhost:3000"}})) "none"))
