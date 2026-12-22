(ns auto-web.ops.csp-report-test
  (:require
   [auto-web.domain.csp-report :as csp-report]
   [auto-web.ops.csp-report    :as sut]
   [clojure.test               :refer [deftest is testing]]
   [jsonista.core              :as json])
  (:import (java.io ByteArrayInputStream)))

(defn- post
  "The handler's response to `body`, and the security events it recorded."
  ([body] (post body {}))
  ([body opts]
   (let [events (atom [])
         resp ((sut/handler
                (assoc opts :event! (fn [kind _req detail] (swap! events conj [kind detail]))))
               {:request-method :post
                :uri "/csp-report"
                :body (ByteArrayInputStream. (.getBytes ^String body "UTF-8"))})]
     [resp @events])))

(defn- reports [body] (csp-report/reports (json/read-value body)))

(deftest violations-are-security-events-test
  (testing "the report-uri format"
    (is
     (=
      [{:status 204
        :headers {}}
       [[:csp-violation "script-src-elem inline /fr/index.html"]]]
      (post
       "{\"csp-report\":{\"document-uri\":\"https://hephaistox.fr/fr/index.html\",\"effective-directive\":\"script-src-elem\",\"blocked-uri\":\"inline\"}}"))))
  (testing "the Reporting API format"
    (is
     (=
      [[:csp-violation "img-src https://x.example /"]]
      (second
       (post
        "[{\"type\":\"csp-violation\",\"body\":{\"effectiveDirective\":\"img-src\",\"blockedURL\":\"https://x.example/a.png\",\"documentURL\":\"https://hephaistox.fr/\"}}]")))))
  (testing "anything else is refused, as an invalid input"
    (is (= [{:status 400
             :headers {}}
            [[:invalid-input "csp-report"]]]
           (post "{\"hello\":1}")))
    (is (= 400 (:status (first (post "not json"))))))
  (testing "a batch of other reports only is no violation and no invalid input"
    (is (= [{:status 204
             :headers {}}
            []]
           (post "[{\"type\":\"deprecation\",\"body\":{\"id\":\"x\",\"message\":\"m\"}}]")))
    (is (= 400 (:status (first (post "[{\"type\":\"deprecation\",\"body\":{},\"extra\":1}]"))))
        "its envelope still follows the closed schema"))
  (testing "a body longer than the maximum is not read"
    (is (= 400
           (:status (first (post "{\"csp-report\":{\"effective-directive\":\"img-src\"}}"
                                 {:max-chars 10})))))
    (let [in (ByteArrayInputStream. (.getBytes (apply str (repeat 100000 "x")) "UTF-8"))]
      ((sut/handler {:event! (fn [& _])
                     :max-chars 10})
       {:request-method :post
        :uri "/csp-report"
        :body in})
      (is (pos? (.available in)) "what follows the maximum stays in the stream"))))

(deftest a-report-cannot-write-into-the-log-test
  (let [[r] (reports (str
                      "{\"csp-report\":{\"effective-directive\":\"img-src https://x.example\","
                      "\"blocked-uri\":\"https://Evil.example/path?token=secret\\nFAKE LOG LINE\","
                      "\"document-uri\":\"https://hephaistox.fr/fr/index.html?token=secret#x\"}}"))]
    (is (= {:directive "img-src"
            :blocked "https://evil.example"
            :page "/fr/index.html"}
           r)
        "the directive's name, the site blocked, the page's path: no parameter, no free text"))
  (is (= "inline" (csp-report/blocked-site "inline")))
  (is (= "data" (csp-report/blocked-site "data:image/png;base64,AAAA")))
  (is (nil? (csp-report/page-path (apply str "/" (repeat 500 "a")))))
  (is (nil? (csp-report/page-path "/fr/<script>"))))

(deftest reports-follow-a-closed-schema-test
  (testing "a field the formats do not have refuses the report"
    (is (nil? (reports "{\"csp-report\":{\"effective-directive\":\"img-src\",\"extra\":1}}")))
    (is (nil? (reports "{\"csp-report\":{\"effective-directive\":\"img-src\"},\"extra\":1}")))
    (is
     (nil?
      (reports
       "[{\"type\":\"csp-violation\",\"extra\":1,\"body\":{\"effectiveDirective\":\"img-src\"}}]"))))
  (testing "a field of another type too"
    (is (nil? (reports "{\"csp-report\":\"x\"}")))
    (is (nil? (reports "{\"csp-report\":{\"effective-directive\":1}}")))
    (is (nil? (reports "{\"csp-report\":{\"line-number\":\"12\"}}")))
    (is (nil? (reports (str
                        "{\"csp-report\":{\"effective-directive\":\"img-src\",\"script-sample\":\""
                        (apply str (repeat 5000 "a"))
                        "\"}}")))
        "a text too long"))
  (testing "a report that names no directive is not one"
    (is (nil? (reports "{\"csp-report\":{}}"))))
  (testing "what a browser really sends is read"
    (is
     (=
      [{:directive "script-src-elem"
        :blocked "inline"
        :page "/fr/index.html"}]
      (reports
       (str
        "{\"csp-report\":{\"document-uri\":\"https://hephaistox.fr/fr/index.html\",\"referrer\":\"\","
        "\"violated-directive\":\"script-src-elem\",\"effective-directive\":\"script-src-elem\","
        "\"original-policy\":\"default-src 'self'\",\"disposition\":\"enforce\","
        "\"blocked-uri\":\"inline\",\"line-number\":12,\"column-number\":3,"
        "\"source-file\":\"https://hephaistox.fr/fr/index.html\",\"status-code\":200,"
        "\"script-sample\":\"\"}}"))))))
