(ns auto-web.domain.stats-page-test
  (:require
   [auto-web.domain.stats-page :as sut]
   [clojure.string             :as str]
   [clojure.test               :refer [deftest is]]))

(deftest days-asked-test
  (is (= 30 (sut/days-asked nil)))
  (is (= 1 (sut/days-asked "days=0")))
  (is (= 366 (sut/days-asked "days=999"))))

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
