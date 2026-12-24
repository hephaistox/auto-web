(ns auto-web.http-request.preferences-properties-test
  "What holds whatever the form, the text or the choice (socle:REQ-STR-001)."
  (:require
   [auto-web.http-request.lang        :as http-lang]
   [auto-web.http-request.preferences :as sut]
   [clojure.string                    :as str]
   [clojure.test.check.clojure-test   :refer [defspec]]
   [clojure.test.check.generators     :as gen]
   [clojure.test.check.properties     :as prop]))

(def ^:private langs [:fr :en :pl])

(def ^:private choose
  (sut/handler {:langs langs
                :default-lang :fr}))

(def ^:private text
  "A text, often holding what leads out of a site, breaks a header or a page."
  (gen/fmap str/join
            (gen/vector (gen/one-of
                         [gen/string
                          (gen/elements
                           ["/"
                            "//"
                            "\\"
                            "\r\n"
                            "https:"
                            "evil.example"
                            "@"
                            "fr"
                            "en"
                            "?"
                            "#"
                            "."
                            "%2f"
                            "<script>"
                            "\""
                            "'"
                            "&"
                            "é"])])
                        0
                        8)))

(def ^:private path
  "A path that names a language, then anything; or anything."
  (gen/one-of [text
               (gen/fmap #(str "/fr/" %) text)
               (gen/fmap #(str "/fr/" (str/join "/" %))
                         (gen/vector (gen/elements ["a" "b.html" "c-d" "" "e?f=1"]) 0 3))]))

(defspec a-choice-never-leads-out-of-the-site-test
         500
         (prop/for-all [path path lang (gen/elements ["fr" "en" "pl" "de"])]
                       (let [{:keys [status headers cookies]} (choose {:form-params {"path" path
                                                                                     "mode" "dark"
                                                                                     "lang" lang}})]
                         (if (= 303 status)
                           (re-matches #"/(fr|en|pl)([/?][!-~]*)?" (get headers "Location"))
                           (and (= 400 status) (nil? cookies) (nil? (get headers "Location")))))))

(defspec every-text-of-the-lists-is-escaped-test
         200
         (prop/for-all [path text action text label text lang-name text]
                       (let [tags (fn [path action label lang-name]
                                    (re-seq #"</?[a-z]+|\"|>"
                                            (sut/controls {:path path
                                                           :lang :fr
                                                           :mode :auto
                                                           :langs langs
                                                           :action action
                                                           :lang-names {:fr lang-name}
                                                           :texts {:fr {:mode label
                                                                        :lang label
                                                                        :auto label
                                                                        :light label
                                                                        :dark label
                                                                        :apply label}}})))]
                         (= (tags "a" "a" "a" "a") (tags path action label lang-name)))))

(defn- sent-back
  "The request of a browser that keeps `cookie`, under `cookie-name`: none when it is removed."
  [cookie-name {:keys [value max-age]}]
  (if (pos? max-age) {:cookies {cookie-name {:value value}}} {}))

(defspec a-mode-kept-is-the-mode-read-test
         50
         (prop/for-all [mode (gen/elements sut/modes)]
                       (= mode (sut/visitor-mode (sent-back "theme" (sut/theme-cookie mode))))))

(defspec a-language-kept-is-the-language-served-test
         200
         (prop/for-all
          [chosen
           (gen/elements langs)
           accepted
           (gen/elements [nil "fr" "en-US,en;q=0.9" "pl,fr;q=0.5" "de"])
           default
           (gen/elements langs)]
          (let [headers {:headers {"accept-language" accepted}}
                cookie (http-lang/lang-cookie headers chosen langs default)]
            (= chosen
               (http-lang/visitor-lang (merge headers (sent-back "lang" cookie)) langs default)))))
