(ns auto-web.browser.lang-fe-test
  "In a real browser, on the address and the page's own head. Where choosing a language leads is checked on the
  catalogue by `test/browser/browser-tests.mjs`, as it leaves the page."
  (:require
   [auto-web.lang-fe :as sut]
   [cljs.test        :refer [deftest is use-fixtures]]
   [clojure.string   :as str]))

(def ^:private address (.-pathname js/location))

(defn- at!
  "Puts the page at `pathname`, its `lang` meta being `meta-lang`."
  [pathname meta-lang]
  (.replaceState js/history nil "" pathname)
  (some-> (.querySelector js/document "meta[name=lang]")
          .remove)
  (when meta-lang
    (let [element (.createElement js/document "meta")]
      (.setAttribute element "name" "lang")
      (.setAttribute element "content" meta-lang)
      (.append (.-head js/document) element))))

(use-fixtures :each {:after #(at! address nil)})

(deftest page-language-test
  (at! "/en/about" "fr")
  (is (= :en (sut/page-language)) "The language the address names first")
  (at! "/about" "en")
  (is (= :en (sut/page-language)) "Then the one the server wrote")
  (at! "/about" nil)
  (is (= :fr (sut/page-language)) "Else the default")
  (is (= :en (sut/page-language #{:fr :en} :en)) "The application's default"))

(deftest browser-accept-language-test
  (is (= (str/join "," (array-seq (.-languages js/navigator))) (sut/browser-accept-language))))

(deftest a-language-the-site-has-not-test
  (at! "/fr/about" nil)
  (let [cookie (.-cookie js/document)]
    (sut/choose-lang! :de)
    (is (= cookie (.-cookie js/document)) "changes nothing")
    (is (= "/fr/about" (.-pathname js/location)))))
