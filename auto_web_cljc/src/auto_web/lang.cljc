(ns auto-web.lang
  "Language for the web: the languages themselves are auto-core's (`auto-core.i18n.language`), an application
  extends them with its own; this namespace translates and reads the languages a browser accepts."
  (:require
   [auto-core.i18n.language :as core-lang]
   [clojure.string          :as str]))

(def possible-langs
  "The languages a page is shown in by default: the ones of auto-core's dictionary. An application with other
  languages passes its own set, e.g. `(core-lang/languages-ids (core-lang/make-automaton-core-languages
  app-languages))`."
  core-lang/dict-core-languages-ids)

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
  [{:weight 100
    :base-lang \"en\"
    :subtag \"US\"}
   {:weight 0.9
    :base-lang \"en\"
    :subtag nil}]
  ```
  A language whose weight is not a number is left out, so a malformed header never fails the request."
  [accept-language-str]
  (when (string? accept-language-str)
    (->> (str/split accept-language-str #",")
         (keep (fn [language-definition-str]
                 (let [[lang params] (map str/trim (str/split language-definition-str #";"))
                       [_q value] (when-not (str/blank? params)
                                    (map str/trim (str/split params #"=")))
                       [base-lang subtag] (when-not (str/blank? lang) (str/split lang #"-"))
                       weight (if (str/blank? params)
                                100
                                (some-> value
                                        parse-double))]
                   (when (and weight (not (str/blank? base-lang)))
                     {:weight weight
                      :base-lang (keyword base-lang)
                      :subtag subtag})))))))

(defn accepted-lang
  "The higher weight language from the `query-langs` matchin one of the `possible-langs`"
  [query-langs possible-langs]
  (->> query-langs
       (filter (fn [{:keys [base-lang]}] (contains? possible-langs base-lang)))
       first
       :base-lang))
