(ns auto-web.ops.body-test
  (:require
   [auto-web.ops.body :as sut]
   [clojure.test      :refer [deftest is]])
  (:import (java.io ByteArrayInputStream InputStream)))

(defn- body [^String s] (ByteArrayInputStream. (.getBytes s "UTF-8")))

(deftest read-at-most-test
  (is (= "été" (sut/read-at-most (body "été") 3)) "characters are counted, not bytes")
  (is (= "" (sut/read-at-most (body "") 3)))
  (is (nil? (sut/read-at-most (body "abcd") 3)))
  (is (nil? (sut/read-at-most nil 3))))

(deftest a-body-without-end-is-not-read-whole-test
  (is (nil? (sut/read-at-most
             (proxy [InputStream] []
               (read
                 ([] 97)
                 ([buf] (java.util.Arrays/fill ^bytes buf (byte 97)) (alength ^bytes buf))
                 ([buf off len]
                  (java.util.Arrays/fill ^bytes buf (int off) (int (+ off len)) (byte 97))
                  len)))
             100))))
