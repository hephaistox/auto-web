(ns auto-web.lang-test
  (:require
   [auto-web.lang :as sut]
   #?(:clj [clojure.test :refer [deftest is]]
      :cljs [cljs.test :refer [deftest is] :include-macros true])))

(deftest into-languages-test
  (is (= [{:weight 1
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
  (is (= [{:weight 1
           :base-lang :fr
           :subtag nil}
          {:weight 0.5
           :base-lang :en
           :subtag nil}]
         (sut/into-languages "fr, en ; q=0.5"))
      "Spaces around the parts are ignored"))

(deftest into-languages-malformed-test
  (is (= [{:weight 1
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
         (sut/accepted-lang [{:weight 1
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
         (sut/accepted-lang [{:weight 1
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
  (is (nil? (sut/accepted-lang [{:weight 1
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


(deftest accepted-lang-weight-test
  (is (= :fr (sut/accepted-lang (sut/into-languages "en;q=0.5,fr") #{:fr :en}))
      "The weight wins over the order")
  (is (= :fr (sut/accepted-lang (sut/into-languages "fr;q=1,en") #{:fr :en}))
      "Equal weights keep their order")
  (is (= :en (sut/accepted-lang (sut/into-languages "fr;q=0,en;q=0.1") #{:fr :en}))
      "A language refused with a weight of 0 is left out")
  (is (= :fr (sut/accepted-lang (sut/into-languages "FR-ca") [:fr])) "Any case, any collection"))

(deftest preferred-lang-test
  (is (= :en (sut/preferred-lang :en "fr" #{:fr :en} :fr)) "The visitor's choice first")
  (is (= :fr (sut/preferred-lang :de "fr" #{:fr :en} :en)) "A choice the site has not is ignored")
  (is (= :en (sut/preferred-lang nil "de,en;q=0.5" #{:fr :en} :fr)) "Then the browser's language")
  (is (= :fr (sut/preferred-lang nil "de" #{:fr :en} :fr)) "Else the default")
  (is (= :fr (sut/preferred-lang nil nil #{:fr :en} :fr)) "No header"))

(deftest choice-kept?-test
  (is (sut/choice-kept? :en "fr" #{:fr :en} :fr) "Another language than the browser's is kept")
  (is (not (sut/choice-kept? :fr "fr" #{:fr :en} :fr)) "The browser's language is not")
  (is (not (sut/choice-kept? :fr nil #{:fr :en} :fr)) "Nor the default")
  (is (not (sut/choice-kept? :de "fr" #{:fr :en} :fr)) "Nor a language the site has not"))

(deftest path-lang-test
  (is (= :fr (sut/path-lang "/fr/about" #{:fr :en})))
  (is (= :en (sut/path-lang "/en" #{:fr :en})) "The language alone")
  (is (= :en (sut/path-lang "/en?a=1" #{:fr :en})) "Before a query")
  (is (nil? (sut/path-lang "/french/about" #{:fr :en})) "A segment beginning as a language")
  (is (nil? (sut/path-lang "/de/about" #{:fr :en})) "A language the site has not")
  (is (nil? (sut/path-lang "/" #{:fr :en})) "The root")
  (is (nil? (sut/path-lang nil #{:fr :en})) "No path")
  (is (nil? (sut/path-lang "/FR/about" #{:fr :en})) "Another case is not the address of the page"))

(deftest path-lang-any-case-test
  (is (= :fr (sut/path-lang-any-case "/FR/about" #{:fr :en})))
  (is (= :en (sut/path-lang-any-case "/en" #{:fr :en})))
  (is (nil? (sut/path-lang-any-case "/French/about" #{:fr :en})))
  (is (nil? (sut/path-lang-any-case nil #{:fr :en}))))

(deftest lang-path-test
  (is (= "/fr/" (sut/lang-path "/" :fr #{:fr :en})) "The root")
  (is (= "/fr/" (sut/lang-path "" :fr #{:fr :en})) "An empty path")
  (is (= "/en/about" (sut/lang-path "/about" :en #{:fr :en})) "The language put before")
  (is (= "/en/about" (sut/lang-path "/fr/about" :en #{:fr :en})) "The language replaced")
  (is (= "/en" (sut/lang-path "/fr" :en #{:fr :en})) "The language alone")
  (is (= "/fr/about" (sut/lang-path "/FR/about" :fr #{:fr :en}))
      "A language in another case replaced"))

(deftest lang-versions-test
  (is (= {:en "/en/about"
          :fr "/fr/about"}
         (sut/lang-versions "/fr/about" #{:fr :en}))))
