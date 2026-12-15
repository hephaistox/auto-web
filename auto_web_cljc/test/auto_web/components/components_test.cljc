(ns auto-web.components.components-test
  "Components called with and without their options (REQ-CMP-002), and the écarts E-01 to E-04 of the review."
  (:require
   [auto-web.components.badge    :as badge]
   [auto-web.components.button   :as button]
   [auto-web.components.img      :as img]
   [auto-web.components.list     :as list]
   [auto-web.components.menu     :as menu]
   [auto-web.components.selector :as selector]
   #?(:clj [clojure.test :refer [deftest is testing]]
      :cljs [cljs.test :refer [deftest is testing] :include-macros true])))

(def logo (:hephaistox-logo img/images))

(defn- texts-of [hiccup] (filter string? (tree-seq coll? seq hiccup)))

(deftest img-test
  (testing "with and without options"
    (is (= (img/cimg :small logo) (img/cimg {} :small logo)))
    (is (= "/images/logos/hephaistox_logo.png" (:src (second (img/cimg :small logo))))))
  (testing "the caller's options are merged"
    (is (= "w3-img-extra" (:class (second (img/cimg {:class "w3-img-extra"} :full logo)))))
    (is (= "100%" (get-in (second (img/cimg :full logo)) [:style :width]))))
  (testing "an image without address shows the « not defined » one"
    (is (= "/images/logos/not_def.png" (:src (second (img/cimg :small {:alt "x"})))))))

(deftest labelled-img-test
  (testing "E-01: the image and its width reach the image"
    (let [h (img/clabelled-img {} logo :small)]
      (is (= "/images/logos/hephaistox_logo.png" (:src (second (nth h 1)))))
      (is (= [:p.w3-small "Hephaistox"] (nth h 2)))))
  (is (= (img/clabelled-img logo :small) (img/clabelled-img {} logo :small)) "without options"))

(deftest icon-test
  (is (= [:i.fa {:class "fa-home"
                 :style nil}]
         (img/cicon "fa-home")))
  (is (= (img/cicon-img logo) (img/cicon-img {} logo))))

(deftest badge-test
  (testing "E-02: without options, no arity error and the text is kept"
    (let [h (badge/cbadge "fa-check" "fa-times" true "Tooltip")]
      (is (= :span.w3-tooltip (first h)))
      (is (some #{"Tooltip"} (texts-of h)))))
  (is (= "fa-times" (get-in (badge/cbadge {} "fa-check" "fa-times" false nil) [2 1 :class]))
      "invalid icon")
  (is (re-find #"^Hephaistox © \d{4}$" (badge/copyright-str))))

(deftest button-test
  (testing "E-03: the text is kept without options, one function under two names"
    (let [h (button/clink-button {:url "/a"} "Go")]
      (is (= "Go" (last h)))
      (is (= "/a" (:href (second h))))
      (is (= h (button/cbutton {:url "/a"} "Go")))))
  (is (= "w3-button w3-ripple x"
         (:class (second (button/clink-button {:class "x"} {:url "/a"} "Go"))))))

(deftest selector-test
  (let [go (fn [p] {:data-page p})
        rel (fn [r] {:data-rel r})
        pages (fn [h]
                (keep #(when (and (vector? %) (= :span.w3-button.w3-small (first %))) (last %)) h))]
    (testing "E-04: without selected, the first item"
      (is (= [1 2 3] (pages (selector/cselector {} {:n 3} go rel)))))
    (testing "the selection is bounded between the first and the last item"
      (is (= [1 2 3]
             (pages (selector/cselector {}
                                        {:n 3
                                         :selected 0}
                                        go
                                        rel))))
      (is (= [1 2 3]
             (pages (selector/cselector {}
                                        {:n 3
                                         :selected 9}
                                        go
                                        rel)))))
    (testing "at most max-before and max-after around the selected one"
      (is (= [3 4 5 6 7]
             (pages (selector/cselector {}
                                        {:n 20
                                         :selected 5
                                         :max-before 2
                                         :max-after 2}
                                        go
                                        rel)))))))

(deftest lists-and-menus-test
  (is (= (list/cbullet [{:label "a"
                         :react-key 1}])
         (list/cbullet {}
                       [{:label "a"
                         :react-key 1}])))
  (is (= (list/csmall-imgs [{:fa-icon "fa-x"}]) (list/csmall-imgs {} [{:fa-icon "fa-x"}])))
  (is (= (menu/chorizontal-text-menu [{:text "A"
                                       :url "/a"}])
         (menu/chorizontal-text-menu {}
                                     [{:text "A"
                                       :url "/a"}])))
  (is (= (menu/cvertical-text-menu [{:text "A"
                                     :url "/a"}])
         (menu/cvertical-text-menu {}
                                   [{:text "A"
                                     :url "/a"}]))))
