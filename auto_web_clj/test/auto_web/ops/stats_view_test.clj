(ns auto-web.ops.stats-view-test
  (:require
   [auto-web.ops.stats-view :as sut]
   [clojure.string          :as str]
   [clojure.test            :refer [deftest is]])
  (:import (java.util Base64)))

(defn- basic
  [user password]
  (str "Basic " (.encodeToString (Base64/getEncoder) (.getBytes (str user ":" password)))))

(deftest the-view-is-reserved-test
  (let [bad (atom 0)
        view (fn [password authorization & [qs]]
               ((sut/handler {:password (constantly password)
                              :counts (fn [_] {["2026-12-08" "view" "/a"] 3})
                              :on-bad-password (fn [_] (swap! bad inc))
                              :realm "Site"})
                (cond-> {:uri "/stats"
                         :query-string qs
                         :headers {}}
                  authorization (assoc-in [:headers "authorization"] authorization))))]
    (is (= 404 (:status (view nil (basic "x" "y"))))
        "without a password set, the view does not exist")
    (let [r (view "s3cret" nil)]
      (is (= 401 (:status r)))
      (is (str/starts-with? (get-in r [:headers "WWW-Authenticate"]) "Basic realm=\"Site\""))
      (is (= 0 @bad) "no password given: not an attempt"))
    (is (= 401 (:status (view "s3cret" (basic "a" "wrong")))))
    (is (= 1 @bad) "a wrong password is told")
    (let [r (view "s3cret" (basic "whoever" "s3cret"))]
      (is (= 200 (:status r)) "the name typed does not matter")
      (is (str/includes? (:body r) "Pages consultées")))
    (let [r (view "s3cret" (basic "vigie" "s3cret") "format=json&days=2")]
      (is (str/starts-with? (get-in r [:headers "Content-Type"]) "application/json"))
      (is (str/includes? (:body r) "\"days\":2")))))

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

(deftest without-a-password-the-site-answers-not-found-test
  (is (= {:status 404
          :body "introuvable"}
         ((sut/handler {:password (constantly nil)
                        :counts (constantly {})
                        :not-found (fn [_]
                                     {:status 404
                                      :body "introuvable"})})
          {:uri "/stats"
           :headers {}}))))

(deftest by-page-and-entry-point-test
  (let [body (sut/page {["2026-12-08" "referrer-page" "/fr/ ← google.com"] 2
                        ["2026-12-08" "security-entry" "/contact — honeypot"] 3}
                       30)]
    (is (str/includes? body "Sites d'origine par page"))
    (is (str/includes? body "/fr/ ← google.com"))
    (is (str/includes? body "Événements de sécurité par page ou point d'entrée"))
    (is (str/includes? body "/contact — honeypot"))))
