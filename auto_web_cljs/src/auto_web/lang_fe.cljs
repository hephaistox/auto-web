(ns auto-web.lang-fe
  "Language strategy from the frontend"
  (:require
   [auto-web.local-storage :as wlocal-storage]))

(def default-lang "The language when nothing tells which one to show: french, as auto-core." :fr)

(defn server-lang
  "The language the server wrote in the page's `lang` meta ([[auto-web.page.builder/all-pages-metas]]), `nil`
  if none."
  []
  (some-> (.querySelector js/document "meta[name=lang]")
          (.getAttribute "content")
          not-empty
          keyword))

(defn page-language
  "Returns the language, the first valid one in that order:

  * First, the one stored in the local storage
  * Then, the language the server wrote in the page (its `lang` meta)
  * In worst case, [[default-lang]]"
  []
  (or (some-> (wlocal-storage/get-ls :lang)
              keyword)
      (server-lang)
      default-lang))

(defn clang
  "The language the server wrote in the page, else [[default-lang]]."
  []
  (or (server-lang) default-lang))
