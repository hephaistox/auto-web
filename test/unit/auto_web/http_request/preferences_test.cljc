(ns auto-web.http-request.preferences-test
  (:require
   [auto-web.http-request.preferences :as sut]
   [clojure.string                    :as str]
   #?@(:clj [[clojure.test :refer [deftest is testing]]]
       :cljs [[cljs.test :refer [deftest is testing] :include-macros true]])))

(def ^:private choose
  (sut/handler {:langs [:fr :en]
                :default-lang :fr}))

(defn- request
  [form]
  {:headers {"accept-language" "fr"}
   :form-params form})

(deftest visitor-mode-test
  (is (= :dark (sut/visitor-mode {:cookies {"theme" {:value "dark"}}})))
  (is (= :auto (sut/visitor-mode {})) "without a choice, the device's")
  (is (= :auto (sut/visitor-mode {:cookies {"theme" {:value "<b>"}}})) "a forged value is ignored"))

(deftest theme-attribute-test
  (is (= [" data-theme=\"dark\"" "" ""] (map sut/theme-attribute [:dark :auto nil]))))

(deftest controls-test
  (let [html (sut/controls {:path "/fr/a\"><script>"
                            :lang :fr
                            :mode :dark
                            :langs [:fr :en]})]
    (testing "the choices in force are shown (REQ-LNG-024)"
      (is (str/includes? html "<option value=\"dark\" selected>Sombre</option>"))
      (is (str/includes? html "<option value=\"fr\" lang=\"fr\" selected>Français</option>"))
      (is (str/includes? html "<option value=\"en\" lang=\"en\">English</option>")))
    (testing "each list is in its visible label (REQ-LNG-027), and a button without JavaScript"
      (is (= 2 (count (re-seq #"<label><span>[^<]+</span> <select " html))))
      (is (str/includes? html "<noscript><button>Appliquer</button></noscript>")))
    (is (not (str/includes? html "<script")) "the path is escaped")
    (is (not (re-find #"style=|\son[a-z]+=" html)) "nothing the content security policy refuses"))
  (testing "a site of one language has no list of languages"
    (is (not (str/includes? (sut/controls {:path "/fr/"
                                           :lang :fr
                                           :mode :auto
                                           :langs [:fr]})
                            "name=\"lang\""))))
  (testing "a language auto-web has no text for speaks english, unless the site gives them"
    (let [polish {:path "/pl/"
                  :lang :pl
                  :mode :auto
                  :langs [:pl :en]}]
      (is (str/includes? (sut/controls polish) ">Light<"))
      (is (str/includes? (sut/controls (assoc polish :texts {:pl {:light "Jasny"}})) ">Jasny<")))))

(deftest handler-test
  (let [answer (fn [form]
                 (let [{:keys [status headers cookies]} (choose (request form))]
                   [status (get headers "Location") (update-vals cookies :value)]))]
    (testing "a choice leads back to its page, and is kept when it is not the default (REQ-LNG-025)"
      (is (= [303 "/fr/a?b=c" {"theme" "dark"}]
             (answer {"path" "/fr/a?b=c"
                      "mode" "dark"
                      "lang" "fr"})))
      (is (= [303
              "/en/a"
              {"theme" ""
               "lang" "en"}]
             (answer {"path" "/fr/a"
                      "mode" "auto"
                      "lang" "en"})))
      (is (= [303
              "/fr/"
              {"theme" "light"
               "lang" ""}]
             (answer {"path" "/en/"
                      "mode" "light"
                      "lang" "fr"}))
          "back to the browser's language: its cookie is removed"))
    (testing "a mode chosen on a page never keeps the language of that page"
      (is (= [303 "/en/" {"theme" "dark"}]
             (answer {"path" "/en/"
                      "mode" "dark"
                      "lang" "en"}))))
    (testing "a site of one language sends no language"
      (is (= [303 "/fr/" {"theme" "dark"}]
             (answer {"path" "/fr/"
                      "mode" "dark"}))))
    (testing "any other form is refused, and leads nowhere (REQ-LNG-026)"
      (doseq [form [nil
                    {}
                    {"path" "/fr/"}
                    {"path" "//evil.example/fr/"
                     "mode" "dark"}
                    {"path" "https://evil.example/fr/"
                     "mode" "dark"}
                    {"path" "/fr/\r\nSet-Cookie: a=b"
                     "mode" "dark"}
                    {"path" "/de/"
                     "mode" "dark"}
                    {"path" "/fr/"
                     "mode" "blue"}
                    {"path" "/fr/"
                     "mode" "dark"
                     "lang" "de"}
                    {"path" "/fr/"
                     "mode" ["dark" "light"]}
                    {"path" ["/fr/" "/fr/"]
                     "mode" "dark"}
                    {"path" "/fr/"
                     "mode" "dark"
                     "a" "b"}]]
        (is (= [400 nil {}] (answer form)) (pr-str form)))))
  (testing "the site may answer a refusal itself"
    (is (= 418
           (:status ((sut/handler {:langs [:fr]
                                   :default-lang :fr
                                   :invalid (constantly {:status 418})})
                     (request {}))))))
  (testing "the cookies are Secure and SameSite, kept a year"
    (is (= {:value "dark"
            :max-age 31536000
            :path "/"
            :secure true
            :same-site :lax}
           (sut/theme-cookie :dark)))
    (is (zero? (:max-age (sut/theme-cookie :auto))))))
