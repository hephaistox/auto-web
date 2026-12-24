(ns auto-web.domain.stats-page-test
  (:require
   [auto-web.domain.stats-page :as sut]
   [clojure.string             :as str]
   [clojure.test               :refer [deftest is]]))

(deftest days-asked-test
  (is (= 30 (sut/days-asked nil)))
  (is (= 1 (sut/days-asked "days=0")))
  (is (= 366 (sut/days-asked "days=999"))))

(deftest valid-query?-test
  (doseq [query [nil "" "days=7" "format=json&days=366" "format=css"]]
    (is (sut/valid-query? query nil) (pr-str query)))
  (doseq [query ["days=0"
                 "days=367"
                 "days=7x"
                 "days="
                 "days"
                 "days=1&days=2"
                 "format=xml"
                 "a=1"
                 "days=7&"
                 "days=7&a=1"]]
    (is (not (sut/valid-query? query nil)) (pr-str query)))
  (is (not (sut/valid-query? "days=91" {:max 90})) "the site's own maximum"))

(deftest the-page-is-in-its-main-zone-test
  (is (re-find #"<body><main><h1>.*</main></body>" (sut/page {} 30))))

(deftest no-inline-script-nor-style-test
  (let [html (sut/page {["2026-12-08" "view" "/a"] 3
                        ["2026-12-08" "js-error" "/a — <script>alert(1)</script>"] 1}
                       2)]
    (is (not (re-find #"(?i)<script" html)) "no script element, even from a counted message")
    (is (not (re-find #"(?i)\son[a-z]+\s*=" html)) "no event handler attribute")
    (is (not (re-find #"(?i)\sstyle\s*=" html)) "no style attribute")))

(deftest the-period-is-a-setting-test
  (is (= 7 (sut/days-asked nil {:default 7})))
  (is (= 90 (sut/days-asked "days=999" {:max 90})))
  (is (= 1000 (sut/days-asked "days=1000" {:max 3650}))))

(deftest by-page-and-entry-point-test
  (let [body (sut/page {["2026-12-08" "referrer-page" "/fr/ ← google.com"] 2
                        ["2026-12-08" "security-entry" "/contact — honeypot"] 3}
                       30)]
    (is (str/includes? body "Sites d'origine par page"))
    (is (str/includes? body "/fr/ ← google.com"))
    (is (str/includes? body "Événements de sécurité par page ou point d'entrée"))
    (is (str/includes? body "/contact — honeypot"))))
