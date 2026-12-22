(ns auto-web.local-storage-test
  (:require
   [auto-web.local-storage :as sut]
   [cljs.test              :refer [deftest is use-fixtures]]))

(defn- fake-local-storage
  "Stands for the browser's `localStorage` in node: a map of strings."
  []
  (let [store (atom {})]
    #js {:getItem (fn [k] (get @store k))
         :setItem (fn [k v] (swap! store assoc k (str v)))
         :removeItem (fn [k] (swap! store dissoc k))}))

(use-fixtures :each
              {:before (fn []
                         (set! (.-localStorage js/globalThis) (fake-local-storage))
                         (set! (.-window js/globalThis) js/globalThis))
               :after
               (fn [] (js-delete js/globalThis "localStorage") (js-delete js/globalThis "window"))})

(deftest set-and-get-test
  (sut/set-ls! "prefs"
               {:theme "dark"
                :sizes [1 2]})
  (is (= "{\"theme\":\"dark\",\"sizes\":[1,2]}" (.getItem js/localStorage "prefs")) "kept as JSON")
  (is (= {:theme "dark"
          :sizes [1 2]}
         (sut/get-ls "prefs"))
      "read back, the keys of its maps as keywords")
  (sut/set-ls! "n" 12)
  (is (= 12 (sut/get-ls "n")))
  (is (nil? (sut/get-ls "absent")) "nothing for a key never set"))

(deftest remove-item-test
  (sut/set-ls! "prefs" {:theme "dark"})
  (sut/remove-item! "prefs")
  (is (nil? (sut/get-ls "prefs"))))
