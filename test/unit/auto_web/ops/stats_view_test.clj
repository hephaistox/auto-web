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
      (is (str/includes? (:body r) "\"days\":2")))
    (is (= 400 (:status (view "s3cret" (basic "a" "s3cret") "days=abc")))
        "a value the view does not know is refused (REQ-FRQ-016)")
    (is (= 401 (:status (view "s3cret" nil "days=abc"))) "the password first")))

(deftest a-blank-password-opens-nothing-test
  (let [req {:headers {"authorization" (basic "a" "")}}]
    (is (not (sut/authorized? req "")))
    (is (not (sut/authorized? req nil)))))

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
