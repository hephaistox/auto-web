(ns auto-web.http-request.lang-test
  (:require
   [auto-web.http-request.lang :as sut]
   [clojure.test               :refer [deftest is]]))

(def langs #{:fr :en})

(deftest cookies-lang-test
  (is (nil? (sut/cookies-lang {})) "no lang returns nil")
  (is (nil? (sut/cookies-lang {:cookies {"lang" {:value "null"}}})) "null")
  (is (= :pl (sut/cookies-lang {:cookies {"lang" {:value ":pl"}}}))))

(deftest request-path-lang-test
  (is (= :en (sut/request-path-lang {:uri "/en/about"} langs)))
  (is (nil? (sut/request-path-lang {:uri "/about"} langs))))

(deftest an-unknown-language-is-ignored-test
  (is (= :fr
         (sut/visitor-lang {:cookies {"lang" {:value ":fr"}}
                            :headers {"accept-language" "en"}}
                           langs
                           :en))
      "the cookie first")
  (is (= :en
         (sut/visitor-lang {:cookies {"lang" {:value "xx"}}
                            :headers {"accept-language" "en"}}
                           langs
                           :fr))
      "a cookie with a language the site has not is ignored")
  (is (= :en (sut/visitor-lang {:headers {"accept-language" "fr;q=x,en"}} langs :fr))
      "a language with an unreadable weight in the browser's list is ignored")
  (is (= :fr (sut/visitor-lang {:headers {"accept-language" "de"}} langs :fr))
      "the default when nothing is known")
  (is (= :fr (sut/visitor-lang {:headers {"host" "hephaistox.en"}} langs :fr))
      "the domain is not a source"))

(deftest lang-redirect-test
  (is (= {:status 302
          :headers {"Location" "/en/about?a=1&b=%20"
                    "Vary" "Accept-Language, Cookie"}}
         (sut/lang-redirect {:uri "/about"
                             :query-string "a=1&b=%20"
                             :headers {"accept-language" "en"}}
                            langs
                            :fr))
      "the same page in the visitor's language, query kept")
  (is (= "/fr/" (get-in (sut/lang-redirect {:uri "/"} langs :fr) [:headers "Location"])) "the root")
  (is (nil? (sut/lang-redirect {:uri "/about\r\nSet-Cookie: x=1"} langs :fr))
      "a line break in the path is never copied")
  (is (nil? (sut/lang-redirect {:uri "/about"
                                :query-string "a=1\nb"}
                               langs
                               :fr))
      "nor in the query")
  (is (nil? (sut/lang-redirect {:uri "/a b"} langs :fr)) "nor a space")
  (is (= "/fr/about"
         (get-in (sut/lang-redirect {:uri "/FR/about"
                                     :headers {"accept-language" "en"}}
                                    langs
                                    :fr)
                 [:headers "Location"]))
      "a language named in another case goes to that language, not before it"))

(deftest lang-cookie-test
  (is (= {:value "en"
          :max-age 31536000
          :path "/"
          :secure true
          :same-site :lax}
         (sut/lang-cookie {:headers {"accept-language" "fr"}} :en langs :fr))
      "a choice that is not the visitor's default is kept a year, Secure and SameSite")
  (is (= {:value ""
          :max-age 0
          :path "/"
          :secure true
          :same-site :lax}
         (sut/lang-cookie {:headers {"accept-language" "en"}} :en langs :fr))
      "choosing the browser's language removes the cookie")
  (is (zero? (:max-age (sut/lang-cookie {} :fr langs :fr))) "choosing the default removes it")
  (is (zero? (:max-age (sut/lang-cookie {:headers {"accept-language" "fr"}} :de langs :fr)))
      "a language the site has not is never kept"))
