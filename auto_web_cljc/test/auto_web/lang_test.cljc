(ns auto-web.lang-test
  (:require
   [auto-web.lang :as sut]
   #?(:clj [clojure.test :refer [deftest is]]
      :cljs [cljs.test :refer [deftest is] :include-macros true])))

(deftest into-languages-test
  (is (= [{:weight 100
           :base-lang :en
           :subtag "US"}
          {:weight 0.9
           :base-lang :en
           :subtag nil}
          {:weight 0.8
           :base-lang :zh
           :subtag "CN"}
          {:weight 0.7
           :base-lang :zh
           :subtag nil}]
         (sut/into-languages "en-US,en;q=0.9,zh-CN;q=0.8,zh;q=0.7")))
  (is (= [{:weight 100
           :base-lang :fr
           :subtag nil}
          {:weight 0.5
           :base-lang :en
           :subtag nil}]
         (sut/into-languages "fr, en ; q=0.5"))
      "Spaces around the parts are ignored"))

(deftest into-languages-malformed-test
  (is (= [{:weight 100
           :base-lang :en
           :subtag nil}]
         (sut/into-languages "fr;q=x,en"))
      "A language with an unreadable weight is left out")
  (is (empty? (sut/into-languages "fr;q=")) "An empty weight is not a number")
  (is (empty? (sut/into-languages ";;")) "No language")
  (is (empty? (sut/into-languages "")) "Empty header")
  (is (empty? (sut/into-languages ",;q=0.5")) "A weight without language"))

(deftest accepted-lang-test
  (is (= :zh
         (sut/accepted-lang [{:weight 100
                              :base-lang :en
                              :subtag "US"}
                             {:weight 0.9
                              :base-lang :en
                              :subtag nil}
                             {:weight 0.8
                              :base-lang :zh
                              :subtag "CN"}
                             {:weight 0.7
                              :base-lang :zh
                              :subtag nil}]
                            #{:zh}))
      "One only matching language")
  (is (= :en
         (sut/accepted-lang [{:weight 100
                              :base-lang :en
                              :subtag "US"}
                             {:weight 0.9
                              :base-lang :en
                              :subtag nil}
                             {:weight 0.8
                              :base-lang :zh
                              :subtag "CN"}
                             {:weight 0.7
                              :base-lang :zh
                              :subtag nil}]
                            #{:zh :en}))
      "The highest weight language is selected")
  (is (nil? (sut/accepted-lang [{:weight 100
                                 :base-lang :en
                                 :subtag "US"}
                                {:weight 0.9
                                 :base-lang :en
                                 :subtag nil}
                                {:weight 0.8
                                 :base-lang :zh
                                 :subtag "CN"}
                                {:weight 0.7
                                 :base-lang :zh
                                 :subtag nil}]
                               #{:non-existing}))
      "No language is selected"))

