(ns auto-web.domain.counts-test
  (:require
   [auto-web.domain.counts :as sut]
   [clojure.test           :refer [deftest is]]))

(def ^:private now 1764936000000)

(def ^:private today (sut/day now))

(deftest bot-test
  (is (sut/bot? "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"))
  (is (sut/bot? "curl/8.4.0"))
  (is (sut/bot? nil) "no User-Agent at all is a robot")
  (is (not (sut/bot?
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 Safari/605.1.15"))))

(deftest referrer-domain-test
  (is (= "google.com" (sut/referrer-domain "https://www.google.com/search?q=x" "example.fr")))
  (is (= "linkedin.com" (sut/referrer-domain "https://linkedin.com/in/someone/" "example.fr"))
      "only the domain: the rest of the address can say who the visitor is")
  (is (nil? (sut/referrer-domain "https://example.fr/fr/index.html" "example.fr"))
      "the site itself")
  (is (nil? (sut/referrer-domain "https://www.example.fr/" "example.fr")))
  (is (nil? (sut/referrer-domain "android-app://com.google" "example.fr"))))

(deftest a-flood-of-names-stays-bounded-test
  (let [m (reduce #(sut/add %1 today "js-error" %2 1 3) {} ["a" "b" "c" "d" "e"])]
    (is (= 4 (count m)) "3 names, then « (autres) »")
    (is (= 2 (get m [today "js-error" "(autres)"])))))
