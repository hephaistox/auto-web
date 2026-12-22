(ns auto-web.lang-fe-test
  (:require
   [auto-web.lang-fe :as sut]
   [cljs.test        :refer [deftest is use-fixtures]]))

(defn- browser
  "Stands for the browser's globals in node: the address `pathname`, the page's `lang` meta `meta-lang` and the
  languages it accepts."
  [pathname meta-lang languages]
  (set! (.-location js/globalThis)
        #js {:pathname pathname
             :search "?a=1"
             :hash "#top"
             :href ""})
  (set! (.-document js/globalThis)
        #js {:cookie ""
             :querySelector (fn [_] (when meta-lang #js {:getAttribute (constantly meta-lang)}))})
  (js/Object.defineProperty js/globalThis
                            "navigator"
                            #js {:value #js {:languages (clj->js languages)
                                             :language (first languages)}
                                 :configurable true}))

(use-fixtures :each
              {:after
               (fn [] (js-delete js/globalThis "location") (js-delete js/globalThis "document"))})

(deftest page-language-test
  (browser "/en/about" "fr" ["fr"])
  (is (= :en (sut/page-language)) "The language the address names first")
  (browser "/about" "en" ["fr"])
  (is (= :en (sut/page-language)) "Then the one the server wrote")
  (browser "/about" nil ["en"])
  (is (= :fr (sut/page-language)) "Else the default")
  (is (= :en (sut/page-language #{:fr :en} :en)) "The application's default"))

(deftest choose-lang!-test
  (browser "/fr/about" nil ["fr-FR" "fr"])
  (sut/choose-lang! :en)
  (is (= "lang=en; path=/; max-age=31536000; SameSite=Lax; Secure" (.-cookie js/document))
      "A language that is not the browser's is kept a year")
  (is (= "/en/about?a=1#top" (.-href js/location)) "The same page in that language")
  (browser "/en/about" nil ["fr-FR" "fr"])
  (sut/choose-lang! :fr)
  (is (= "lang=; path=/; max-age=0; SameSite=Lax; Secure" (.-cookie js/document))
      "Choosing the browser's language removes the cookie")
  (is (= "/fr/about?a=1#top" (.-href js/location)))
  (browser "/fr/about" nil ["fr"])
  (sut/choose-lang! :de)
  (is (= "" (.-cookie js/document)) "A language the site has not changes nothing")
  (is (= "" (.-href js/location))))
