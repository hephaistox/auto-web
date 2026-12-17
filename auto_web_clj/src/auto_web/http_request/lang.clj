(ns auto-web.http-request.lang
  "The language of a request, in the path of its address (`/fr/…`), as the socle asks (socle:REQ-LAN-001, socle:REQ-LAN-002,
  socle:REQ-REF-006): a page has one address per language, an address naming no language is redirected to the
  visitor's, and the `lang` cookie keeps only a choice the visitor made."
  (:require
   [auto-web.lang  :refer [choice-kept?
                           lang-cookie-max-age
                           lang-path
                           path-lang
                           path-lang-any-case
                           preferred-lang]]
   [clojure.string :as str]))

(defn- ->lang
  "The language keyword of `s`, a string as `\"fr\"` or `\":fr\"`, or a keyword; `nil` for a blank or a `\"null\"`."
  [s]
  (cond
    (keyword? s) s
    (not (string? s)) nil
    :else (let [s (str/lower-case (str/trim s))
                s (if (str/starts-with? s ":") (subs s 1) s)]
            (when-not (or (str/blank? s) (= "null" s)) (keyword s)))))

(defn accept-lang-str
  "The accepted language's string in a request: e.g: `\"en-US,en;q=0.9\"`"
  [http-request]
  (get-in http-request [:headers "accept-language"]))

(defn cookies-lang
  "Language defined in the cookies under the `lang` key"
  [http-request]
  (->lang (get-in http-request [:cookies "lang" :value])))

(defn request-path-lang
  "The language of `possible-langs` that the path of the request names, `:fr` for `/fr/about`, else `nil`."
  [http-request possible-langs]
  (path-lang (:uri http-request) possible-langs))

(defn visitor-lang
  "The language served to the visitor of a request whose address names none (socle:REQ-LAN-001): the one of
  the `lang` cookie, else the first of `possible-langs` the browser accepts, else `default-lang`. A language
  the site has not is ignored, wherever it comes from."
  [http-request possible-langs default-lang]
  (preferred-lang (cookies-lang http-request)
                  (accept-lang-str http-request)
                  possible-langs
                  default-lang))

(def ^:private address-chars
  "The closed list of characters a path or a query may hold to be copied into a redirection: those an address
  may carry (RFC 3986), never a space nor a line break (socle:REQ-LAN-005)."
  #"[A-Za-z0-9\-._~!$&'()*+,;=:@%/?]*")

(defn lang-redirect
  "The redirection of a request whose path names no language of `possible-langs` to the same page in the
  visitor's language (socle:REQ-LAN-002), query kept: a `302`, as the target depends on the visitor. A path
  naming a language in another case, `/FR/about`, goes to that language, `/fr/about`. `nil` when
  the path or the query holds a character outside the closed list, the site then answers « not found » (
  socle:REQ-LAN-005)."
  [http-request possible-langs default-lang]
  (let [uri (or (:uri http-request) "/")
        query (:query-string http-request)]
    (when (and (re-matches address-chars uri) (or (nil? query) (re-matches address-chars query)))
      {:status 302
       :headers {"Location" (str (lang-path
                                  uri
                                  (or (path-lang-any-case uri possible-langs)
                                      (visitor-lang http-request possible-langs default-lang))
                                  possible-langs)
                                 (when-not (str/blank? query) (str "?" query)))
                 "Vary" "Accept-Language, Cookie"}})))

(defn lang-cookie
  "The `lang` cookie of the response to a visitor choosing `lang`: kept a year when it is not the language the
  visitor gets without choosing, else removed, so that no cookie stays for the default (socle:REQ-TRC-003).
  `Secure` and `SameSite=Lax` (socle:REQ-SWB-004); it stays readable by scripts, being a display preference.
  The site puts it in the response's `:cookies` under `\"lang\"`, through ring's `wrap-cookies`."
  [http-request lang possible-langs default-lang]
  (merge {:path "/"
          :secure true
          :same-site :lax}
         (if (choice-kept? lang (accept-lang-str http-request) possible-langs default-lang)
           {:value (name lang)
            :max-age lang-cookie-max-age}
           {:value ""
            :max-age 0})))
