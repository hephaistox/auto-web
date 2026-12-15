(ns auto-web.components.server-rendering-test
  "Components rendered by the server: no inline JavaScript (REQ-NFR-008, socle REQ-SWB-005)."
  (:require
   [auto-web.assembled.people-card :as people-card]
   [auto-web.components.lang       :as lang]
   [clojure.test                   :refer [deftest is testing]]
   [hiccup2.core                   :as hiccup]))

(defn- attrs-of
  "Attribute maps found anywhere in `hiccup`."
  [hiccup]
  (->> (tree-seq coll? seq hiccup)
       (filter #(and (vector? %) (keyword? (first %)) (map? (second %))))
       (map second)))

(defn- inline-handler?
  "The HTML rendered from `hiccup` holds an event handler attribute or a script."
  [hiccup]
  (re-find #"(?i)\son[a-z-]*=|<script" (str (hiccup/html hiccup))))

(deftest lang-bar-test
  (testing "E-12: links with ?lang=, no inline handler"
    (let [h (lang/clang-bar :fr [:fr :en])]
      (is (= #{"?lang=fr" "?lang=en"} (set (keep :href (attrs-of h)))))
      (is (not (inline-handler? h)))
      (is (some #{[:u "fr"]} (tree-seq coll? seq h)) "the current language is underlined"))))

(deftest people-card-test
  (testing "E-05: no inline handler, the modal keeps its id"
    (let [h (people-card/cpeople-card-with-modal {} :anna [] {:url "/a.png"} "Anna" "CTO" "Bio")]
      (is (not (inline-handler? h)))
      (is (some #{:anna} (keep :id (attrs-of h)))))))
