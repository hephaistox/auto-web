(ns auto-web.lang
  "Language for the web: the languages themselves are auto-core's (`auto-core.i18n.language`), an application
  extends them with its own; this namespace translates, reads the languages a browser accepts, and puts the
  language in the path of an address (`/fr/…`), the server and the browser sharing the same rules."
  (:require
   [auto-core.i18n.language :as core-lang]
   [clojure.string          :as str]))

(def possible-langs
  "The languages a page is shown in by default: the ones of auto-core's dictionary. An application with other
  languages passes its own set, e.g. `(core-lang/languages-ids (core-lang/make-automaton-core-languages
  app-languages))`."
  core-lang/dict-core-languages-ids)

(def default-lang "The language when nothing tells which one to show: french, as auto-core." :fr)

(defn tr
  "Translate the key `k` based on `dic` entries and langauge `l`.

  The `default` is used if not found, otherwise nil is returned."
  ([dic l k] (tr dic l k nil))
  ([dic l k default] (get-in dic [k l] default)))

(defn validate
  "Check if all elements have both all languages"
  [dic langs]
  (let [langs (set langs)]
    (->> dic
         (filter (fn [[_k dic-entry]] (not= langs (set (keys dic-entry)))))
         (into {}))))

(defn into-languages
  "A query string like `en-US,en;q=0.9` returns a collection of language maps:
  ```
  [{:weight 1
    :base-lang :en
    :subtag \"US\"}
   {:weight 0.9
    :base-lang :en
    :subtag nil}]
  ```
  The weight is 1 when not given, the base language is in lower case. A language whose weight is not a number is
  left out, so a malformed header never fails the request."
  [accept-language-str]
  (when (string? accept-language-str)
    (->> (str/split accept-language-str #",")
         (keep (fn [language-definition-str]
                 (let [[lang params] (map str/trim (str/split language-definition-str #";"))
                       [_q value] (when-not (str/blank? params)
                                    (map str/trim (str/split params #"=")))
                       [base-lang subtag] (when-not (str/blank? lang) (str/split lang #"-"))
                       weight (if (str/blank? params)
                                1
                                (some-> value
                                        parse-double))]
                   (when (and weight (not (str/blank? base-lang)))
                     {:weight weight
                      :base-lang (keyword (str/lower-case base-lang))
                      :subtag subtag})))))))

(defn accepted-lang
  "The language of `possible-langs` the browser prefers among `query-langs` (see [[into-languages]]): by
  decreasing weight, in their order when weights are equal, a language refused with a weight of 0 left out;
  `nil` when none."
  [query-langs possible-langs]
  (let [possible-langs (set possible-langs)]
    (->> query-langs
         (filter (fn [{:keys [base-lang weight]}]
                   (and (pos? weight) (contains? possible-langs base-lang))))
         (sort-by (comp - :weight))
         first
         :base-lang)))

(defn preferred-lang
  "The language served to a visitor arriving at an address that names none (socle:REQ-LAN-001): `chosen`,
  the language the visitor chose before, when it is one of `possible-langs`; else the first of them the browser
  accepts (`accept-language`, the header's string); else `default`."
  [chosen accept-language possible-langs default]
  (or (when (contains? (set possible-langs) chosen) chosen)
      (accepted-lang (into-languages accept-language) possible-langs)
      default))

(defn choice-kept?
  "Whether a visitor choosing `lang` has it kept in the `lang` cookie: only when it is a language of
  `possible-langs` and not the one the visitor gets without choosing (socle:REQ-TRC-003, socle:REQ-LAN-001)."
  [lang accept-language possible-langs default]
  (and (contains? (set possible-langs) lang)
       (not= lang (preferred-lang nil accept-language possible-langs default))))

(def lang-cookie-max-age "How long, in seconds, the `lang` cookie keeps a choice: a year." 31536000)

(defn path-lang
  "The language of `possible-langs` that the first segment of `path` names, `:fr` for `/fr/about`; `nil` when
  it names none."
  [path possible-langs]
  (when (string? path)
    (let [l (some->> path
                     (re-find #"^/([^/?#]+)(?:[/?#]|$)")
                     second
                     keyword)]
      (when (contains? (set possible-langs) l) l))))

(defn path-lang-any-case
  "The language of `possible-langs` that the first segment of `path` names whatever its case, `:fr` for
  `/FR/about` as for `/fr/about`; `nil` when it names none."
  [path possible-langs]
  (when (string? path)
    (let [l (some->> path
                     (re-find #"^/([^/?#]+)(?:[/?#]|$)")
                     second
                     str/lower-case
                     keyword)]
      (when (contains? (set possible-langs) l) l))))

(defn lang-path
  "`path` in the language `lang`: the language of `possible-langs` it names replaced, or `/<lang>` put before
  it, `/fr/` for `/`. A language named in another case is replaced too: `/FR/about` is `/fr/about`."
  [path lang possible-langs]
  (let [path (if (str/blank? path) "/" path)
        path (if (str/starts-with? path "/") path (str "/" path))]
    (if (path-lang-any-case path possible-langs)
      (str/replace-first path #"^/[^/?#]+" (str "/" (name lang)))
      (str "/" (name lang) path))))

(defn lang-versions
  "The path of each language version of the page at `path`, `{:en \"/en/about\" :fr \"/fr/about\"}`, for the
  links between them (`hreflang`) and the reference address of each (socle:REQ-REF-001, socle:REQ-REF-006)."
  [path possible-langs]
  (into (sorted-map) (map (fn [l] [l (lang-path path l possible-langs)])) possible-langs))
