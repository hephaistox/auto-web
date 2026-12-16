(ns auto-web.lang-fe
  "The language in the browser, with the server's rules (`auto-web.lang`): the page's language is the one its
  address names, and choosing a language keeps it in the `lang` cookie only when it is not the visitor's default."
  (:require
   [auto-web.lang  :as lang]
   [clojure.string :as str]))

(defn server-lang
  "The language the server wrote in the page's `lang` meta, `nil` if none."
  []
  (some-> (.querySelector js/document "meta[name=lang]")
          (.getAttribute "content")
          not-empty
          keyword))

(defn page-language
  "The language of the page, the first one found in that order:

  * the one of `langs` (default [[auto-web.lang/possible-langs]]) that its address names (`/fr/…`)
  * the language the server wrote in the page (its `lang` meta)
  * `default-lang` (default [[auto-web.lang/default-lang]])"
  ([] (page-language lang/possible-langs lang/default-lang))
  ([langs default-lang]
   (or (lang/path-lang (.-pathname js/location) langs) (server-lang) default-lang)))

(defn browser-accept-language
  "The languages the browser accepts, as the `Accept-Language` string it sends."
  []
  (str/join ","
            (or (some-> js/navigator
                        .-languages
                        seq)
                [(.-language js/navigator)])))

(defn choose-lang!
  "The visitor chooses `lang` among `langs` (default [[auto-web.lang/possible-langs]]): the `lang` cookie keeps it
  for a year when it is not the language the visitor gets without choosing (`default-lang` when the browser
  accepts none of `langs`), else it is removed (socle REQ-TRC-003), and the browser goes to the same page in
  that language. A language not among `langs` changes nothing."
  ([lang] (choose-lang! lang lang/possible-langs lang/default-lang))
  ([lang langs default-lang]
   (when (contains? (set langs) lang)
     (set! (.-cookie js/document)
           (if (lang/choice-kept? lang (browser-accept-language) langs default-lang)
             (str "lang="
                  (name lang)
                  "; path=/; max-age="
                  lang/lang-cookie-max-age
                  "; SameSite=Lax; Secure")
             "lang=; path=/; max-age=0; SameSite=Lax; Secure"))
     (set! (.-href js/location)
           (str (lang/lang-path (.-pathname js/location) lang langs)
                (.-search js/location)
                (.-hash js/location))))))
