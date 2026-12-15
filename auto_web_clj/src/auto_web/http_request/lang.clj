(ns auto-web.http-request.lang
  "Parse a request to determine the language to display.

  A [[default-be-strategy]] is provided, but you can also build your own by assembling [[query-lang]],
  [[cookies-lang]], [[accepted-lang-request]] and [[tld-lang]]; [[known-lang]] keeps only a language of the
  site."
  (:require
   [auto-web.http-request.url :as url]
   [auto-web.lang             :refer [accepted-lang into-languages]]
   [clojure.string            :as str]))

(defn- ->lang
  "The language keyword of `s`, a string as `\"fr\"` or `\":fr\"`, or a keyword; `nil` for a blank or a `\"null\"`."
  [s]
  (cond
    (keyword? s) s
    (not (string? s)) nil
    :else (let [s (str/lower-case (str/trim s))
                s (if (str/starts-with? s ":") (subs s 1) s)]
            (when-not (or (str/blank? s) (= "null" s)) (keyword s)))))

(defn known-lang
  "`lang` when it is one of `possible-langs`, else `nil`: a language the site has not is never served
  (REQ-LNG-013)."
  [lang possible-langs]
  (when (contains? (set possible-langs) lang) lang))

(defn accept-lang-str
  "The accepted language's string in a request: e.g: `\"en-US,en;q=0.9\"`"
  [http-request]
  (get-in http-request [:headers "accept-language"]))

(defn accepted-lang-request
  "The language matching one possible-lang among `query-langs`"
  [http-request possible-langs]
  (-> http-request
      accept-lang-str
      into-languages
      (accepted-lang possible-langs)))

(defn tld-lang
  "The tld in the host of the http-request, e.g. `\"fr\"` for `hephaistox.fr`"
  [http-request]
  (-> http-request
      (get-in [:headers "host"])
      url/extract-tld))

(defn query-lang
  "Language asked in the address, by the `lang` parameter (`?lang=fr`), as a choice in the language bar of a
  page rendered by the server (REQ-LNG-015)."
  [http-request]
  (->lang (or (get-in http-request [:query-params "lang"])
              (get-in http-request [:params :lang])
              (some->> (:query-string http-request)
                       (re-find #"(?:^|&)lang=([^&]*)")
                       second))))

(defn cookies-lang
  "Language defined in the cookies under the `lang` key"
  [http-request]
  (->lang (get-in http-request [:cookies "lang" :value])))

(defn default-be-strategy
  "For the backend, the first language of the site found in: the address (`?lang=`), the cookie, the languages
  the browser accepts, the domain's tld. Any other language is ignored, wherever it comes from (REQ-LNG-008,
  REQ-LNG-013)."
  [http-request possible-langs]
  (or (known-lang (query-lang http-request) possible-langs)
      (known-lang (cookies-lang http-request) possible-langs)
      (accepted-lang-request http-request (set possible-langs))
      (known-lang (->lang (tld-lang http-request)) possible-langs)))
