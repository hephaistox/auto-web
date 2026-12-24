(ns auto-web.doc-examples-test
  "The examples of the documentation of the namespaces are run as they are written (socle:REQ-LIV-009)"
  (:require
   [auto-web.domain.limits :as limits]
   [auto-web.lang          :as lang]
   [clojure.edn            :as edn]
   [clojure.test           :refer [deftest is]]))

(defn- example
  "The data between the code fences of a documentation"
  [doc]
  (edn/read-string (second (re-find #"(?s)```(?:clojure)?\n(.*?)```" doc))))

(deftest into-languages-example-test
  (is (= (example (:doc (meta #'lang/into-languages))) (lang/into-languages "en-US,en;q=0.9"))))

(deftest rule-example-test
  (let [rule (example (:doc (meta (the-ns 'auto-web.domain.limits))))
        written (assoc rule :match (constantly true))
        filled-in (fn [r] (dissoc (first (limits/validated-rules [r] {})) :max-delay-ms))]
    (is (= 'fn (first (:match rule))))
    (is (= written (filled-in written)) "The rule is accepted as it is written")
    (is (= written (filled-in (dissoc written :scope :slow-from :proof-from)))
        "The defaults are those the example announces")))
