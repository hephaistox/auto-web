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

(deftest query-lang-test
  (is (= :en (sut/query-lang {:query-string "a=1&lang=en"})) "from the query string")
  (is (= :pl (sut/query-lang {:query-params {"lang" "PL"}})) "from ring's params")
  (is (nil? (sut/query-lang {:query-string "language=en"}))))

(deftest an-unknown-language-is-ignored-test
  (let [langs #{:fr :en}]
    (is (= :en
           (sut/default-be-strategy {:query-string "lang=en"
                                     :cookies {"lang" {:value "fr"}}}
                                    langs))
        "the address first")
    (is (= :fr
           (sut/default-be-strategy {:cookies {"lang" {:value ":fr"}}
                                     :headers {"accept-language" "en"}}
                                    langs))
        "then the cookie")
    (is (= :en
           (sut/default-be-strategy {:cookies {"lang" {:value "xx"}}
                                     :headers {"accept-language" "en"}}
                                    langs))
        "a cookie with a language the site has not is ignored")
    (is (= :fr (sut/default-be-strategy {:headers {"host" "hephaistox.fr"}} langs))
        "then the domain")
    (is (= :en (sut/default-be-strategy {:headers {"accept-language" "fr;q=x,en"}} langs))
        "a language with an unreadable weight in the browser's list is ignored")
    (is (nil? (sut/default-be-strategy {:query-string "lang=xx"
                                        :headers {"host" "hephaistox.com"}}
                                       langs))
        "nothing known")))
