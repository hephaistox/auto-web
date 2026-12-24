(ns auto-web.ops.body
  "Reading the body of a request within a bound: what a client sends beyond it is never read."
  (:require
   [clojure.java.io :as io]))

(defn read-at-most
  "The body as a text of at most `max-chars` characters; nil for a longer one, whose rest is not read, or without a
  body."
  [body max-chars]
  (when body
    (with-open [r (io/reader body :encoding "UTF-8")]
      (let [buf (char-array (inc max-chars))]
        (loop [off 0]
          (let [k (if (< off (alength buf)) (.read r buf off (- (alength buf) off)) -1)]
            (cond
              (nat-int? k) (recur (+ off k))
              (<= off max-chars) (String. buf 0 off))))))))
