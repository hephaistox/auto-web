(ns auto-web.logs-test
  "What auto-web writes in the journal of the site when something throws: the class and the stack, never the message nor
  the data, which may quote what was received (socle:REQ-JRN-004)."
  (:require
   [auto-web.middleware          :as middleware]
   [auto-web.ops.health          :as health]
   [auto-web.ops.security-events :as security-events]
   [auto-web.ops.stats           :as stats]
   [clojure.string               :as str]
   [clojure.test                 :refer [are deftest is]])
  (:import (java.util.logging Handler LogRecord Logger)))

(defn- logged
  "What `f` writes in the journal, which goes to `java.util.logging` without another backend."
  [f]
  (let [lines (atom [])
        root (Logger/getLogger "")
        handler (proxy [Handler] []
                  (publish [^LogRecord r] (swap! lines conj (.getMessage r)))
                  (flush [])
                  (close []))]
    (.addHandler root handler)
    (try (f) (finally (.removeHandler root handler)))
    (str/join "\n" @lines)))

(defn- fail! [& _] (throw (ex-info "user@example.com" {:token "t0ken"})))

(deftest an-exception-is-logged-without-its-message-test
  (are [f] (let [text (logged f)]
             (is (str/includes? text "clojure.lang.ExceptionInfo\n  at ") "its class and its stack")
             (is (not (re-find #"example\.com|t0ken" text)) "neither its message nor its data"))
   #((middleware/wrap-exception-handling fail! (constantly {:status 500})) {})
   #(health/check "database" fail!)
   #((stats/wrap-stats (constantly {:status 200}) fail! (constantly false)) {})
   #(stats/flush! (atom {["2026-01-01" "view" "/"] 1}) fail!)
   #(security-events/event! (security-events/tracker {:on-event! fail!}) :honeypot {:uri "/"})))
