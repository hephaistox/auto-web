(ns auto-web.page.builder-test
  (:require
   [auto-web.page.builder :as sut]
   #?(:clj [clojure.test :refer [deftest is testing]]
      :cljs [cljs.test :refer [deftest is testing] :include-macros true])))

(defn- inline-js?
  "A script element with a content, or an event handler attribute, anywhere in `hiccup` (REQ-NFR-008)."
  [hiccup]
  (some (fn [x]
          (and (vector? x)
               (keyword? (first x))
               (or (and (re-find #"^script" (name (first x))) (some string? (rest x)))
                   (and (map? (second x))
                        (some (fn [[k v]] (and (re-find #"^on-?" (name k)) (string? v)))
                              (second x))))))
        (tree-seq coll? seq hiccup)))

(deftest all-pages-metas-test
  (let [metas (sut/all-pages-metas "Titre" nil :fr)]
    (is (some #{[:title "Titre"]} metas))
    (is (some #{[:meta {:name "lang"
                        :content :fr}]}
              metas)
        "the language the browser reads back")
    (is (some #{[:link {:rel "icon"
                        :href "/favicon.ico"}]}
              metas)
        "a default icon")))

(deftest seo-page-metas-test
  (is (= ["author" "description" "image" "og:url"]
         (map (comp :name second) (sut/seo-page-metas "a" "d" "i" "u")))))

(deftest stylesheets-and-scripts-test
  (is (= "print" (:media (second (sut/print-css-meta {:url "/p.css"})))))
  (is (= "/s.js" (:src (second (sut/js-script-link {:url "/s.js"}))))))

(deftest merge-opts-test
  (is (= {:class "a b"
          :style {:x 1
                  :y 2}
          :id "i"}
         (sut/merge-opts {:class "a"
                          :style {:x 1}}
                         {:class "b"
                          :style {:y 2}
                          :id "i"}))))

(deftest no-inline-javascript-test
  (testing "REQ-NFR-008: page builders"
    (is (not (inline-js? (sut/all-pages-metas "t" nil :fr))))
    (is (not (inline-js? (sut/css-meta {:url "/a.css"}))))
    (is (not (inline-js? (sut/js-script-link {:url "/a.js"}))))))
