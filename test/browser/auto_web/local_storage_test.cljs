(ns auto-web.local-storage-test
  "In a real browser, with its own `localStorage`."
  (:require
   [auto-web.local-storage          :as sut]
   [cljs.test                       :refer [deftest is use-fixtures]]
   [clojure.test.check.clojure-test :refer-macros [defspec]]
   [clojure.test.check.generators   :as gen]
   [clojure.test.check.properties   :as prop]))

(use-fixtures :each {:after #(.clear js/localStorage)})

(deftest set-and-get-test
  (sut/set-ls! "prefs"
               {:theme "dark"
                :sizes [1 2]})
  (is (= "{\"theme\":\"dark\",\"sizes\":[1,2]}" (.getItem js/localStorage "prefs")) "kept as JSON")
  (is (= {:theme "dark"
          :sizes [1 2]}
         (sut/get-ls "prefs"))
      "read back, the keys of its maps as keywords")
  (sut/set-ls! "prefs" {:user/theme "dark"})
  (is (= {:user/theme "dark"} (sut/get-ls "prefs")) "the namespace of a key is kept")
  (sut/set-ls! "n" 12)
  (is (= 12 (sut/get-ls "n")))
  (is (nil? (sut/get-ls "absent")) "nothing for a key never set"))

(deftest any-short-key-test
  (let [letters (map char (concat (range 65 91) (range 97 123)))
        value (into {}
                    (map (fn [k] [(keyword k) -1]))
                    (concat (map str letters) (for [a letters b letters] (str a b))))]
    (sut/set-ls! "value" value)
    (is (= value (sut/get-ls "value")) "a key may be a name the compiler gives")))

(deftest remove-item-test
  (sut/set-ls! "prefs" {:theme "dark"})
  (sut/remove-item! "prefs")
  (is (nil? (sut/get-ls "prefs"))))

(def ^:private json-value
  "What JSON writes: texts, whole numbers, booleans, nothing, vectors and maps of keywords."
  (gen/recursive-gen
   (fn [inner] (gen/one-of [(gen/vector inner) (gen/map (gen/fmap keyword gen/string) inner)]))
   (gen/one-of [gen/string gen/small-integer gen/boolean (gen/return nil)])))

(defspec
 a-value-is-read-as-it-was-written-test
 200
 (prop/for-all [value json-value] (sut/set-ls! "value" value) (= value (sut/get-ls "value"))))
