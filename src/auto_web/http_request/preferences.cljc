(ns auto-web.http-request.preferences
  "The language and the display mode a visitor chooses: the two drop-down lists of a site's header, and what the
  server does of a choice. They work without JavaScript (socle:REQ-AFF-001, socle:REQ-SOB-001); with it, `preferences.js` spares
  the button.

  A choice is kept a year in a cookie of its own, `lang` (`auto-web.http-request.lang`) and `theme`, only when it is not the
  default (socle:REQ-TRC-002, socle:REQ-TRC-003). The site puts [[controls]] in its pages, the `theme-attribute` on their
  `html` element, and [[handler]] behind ring's `wrap-params` and `wrap-cookies`."
  (:require
   [auto-core.i18n.language    :as core-lang]
   [auto-web.http-request.lang :as http-lang]
   [auto-web.lang              :as lang]
   [clojure.string             :as str]))

(def modes
  "The display modes; the automatic one follows the device (socle:REQ-AFF-002)."
  [:auto :light :dark])

(defn- among
  "The keyword of `choices` named `s`."
  [choices s]
  (some #(when (= s (name %)) %) choices))

(defn visitor-mode
  "The mode the visitor chose, the `theme` cookie; `:auto` without one, or for a value that is no mode."
  [http-request]
  (or (among (rest modes) (get-in http-request [:cookies "theme" :value])) :auto))

(defn theme-attribute
  "The attribute of the `html` element for `mode`, with a space before it, `\" data-theme=\\\"dark\\\"\"`: the style
  of the site follows it, and the device without it, as in the automatic mode."
  [mode]
  (if (some #{mode} (rest modes)) (str " data-theme=\"" (name mode) "\"") ""))

(defn theme-cookie
  "The `theme` cookie of the response to a visitor choosing `mode`: removed for the automatic one."
  [mode]
  (merge {:path "/"
          :secure true
          :same-site :lax}
         (if (some #{mode} (rest modes))
           {:value (name mode)
            :max-age lang/lang-cookie-max-age}
           {:value ""
            :max-age 0})))

(def texts
  "What the lists say, by language; an application adds its own languages by the `:texts` of [[controls]]."
  {:en {:mode "Display mode"
        :lang "Language (the page changes at once)"
        :auto "Auto"
        :light "Light"
        :dark "Dark"
        :apply "Apply"}
   :fr {:mode "Mode d'affichage"
        :lang "Langue (la page change aussitôt)"
        :auto "Auto"
        :light "Clair"
        :dark "Sombre"
        :apply "Appliquer"}})

(defn- escape
  [s]
  (str/escape (str s)
              {\& "&amp;"
               \< "&lt;"
               \> "&gt;"
               \" "&quot;"}))

(defn- option
  [value selected? attributes text]
  (str "<option value=\""
       (escape value)
       "\""
       attributes
       (when selected? " selected")
       ">"
       (escape text)
       "</option>"))

(defn controls
  "The HTML of the two lists, for the page at `path` shown in `lang` and `mode`: a form of class `preferences`,
  the site gives its style. `langs` are the site's languages, in the order shown; with one only, there is no list
  of languages. Options:

  - `:action`     the address of [[handler]], `/preferences` by default;
  - `:lang-names` `{lang name}`, each in its own language, auto-core's by default;
  - `:texts`      as [[texts]], added to them."
  [{:keys [path lang mode langs action lang-names]
    :as options}]
  (let [t (get (merge texts (:texts options)) lang (:en texts))
        lang-name
        (fn [l]
          (or (get lang-names l) (:desc (core-lang/language core-lang/core-languages l)) (name l)))]
    (str "<form class=\"preferences\" method=\"post\" action=\""
         (escape (or action "/preferences"))
         "\"><input type=\"hidden\" name=\"path\" value=\""
         (escape path)
         "\"><select name=\"mode\" autocomplete=\"off\" aria-label=\""
         (escape (:mode t))
         "\">"
         (str/join (for [m modes] (option (name m) (= m mode) nil (get t m))))
         "</select>"
         (when (next langs)
           (str
            "<select name=\"lang\" autocomplete=\"off\" aria-label=\""
            (escape (:lang t))
            "\">"
            (str/join
             (for [l langs]
               (option (name l) (= l lang) (str " lang=\"" (escape (name l)) "\"") (lang-name l))))
            "</select>"))
         "<noscript><button>"
         (escape (:apply t))
         "</button></noscript></form>")))

(def ^:private site-path
  "A path of the site, that a redirection may lead to: never another site's, `//evil.example`, nor a line break."
  #"/(?:[A-Za-z0-9\-._~%][A-Za-z0-9\-._~%/]*)?(?:\?[A-Za-z0-9\-._~%&=+]*)?")

(defn handler
  "The handler of the form of [[controls]], for the site's `langs` and `default-lang`: keeps the choices, and leads
  back to the page, in the language chosen. The language is a choice only when it is not the one of the page: choosing a
  mode on a page reached by a link never keeps the language of that page.

  A form that is not that of [[controls]] is given to `invalid`, a handler: a 400 by default."
  [{:keys [langs default-lang invalid]}]
  (let [invalid (or invalid
                    (constantly {:status 400
                                 :headers {"Content-Type" "text/plain; charset=utf-8"}
                                 :body "Unknown choice"}))]
    (fn [{:keys [form-params]
          :as http-request}]
      (let [{:strs [path mode lang]} form-params
            chosen-mode (among modes mode)
            page-lang (when (string? path) (lang/path-lang path langs))
            chosen-lang (if (contains? form-params "lang") (among langs lang) page-lang)]
        (if (and (string? path)
                 (re-matches site-path path)
                 page-lang
                 chosen-mode
                 chosen-lang
                 (every? #{"path" "mode" "lang"} (keys form-params)))
          {:status 303
           :headers {"Location" (lang/lang-path path chosen-lang langs)
                     "Cache-Control" "no-store"}
           :cookies (cond-> {"theme" (theme-cookie chosen-mode)}
                      (not= page-lang chosen-lang)
                      (assoc "lang"
                             (http-lang/lang-cookie http-request chosen-lang langs default-lang)))}
          (invalid http-request))))))
