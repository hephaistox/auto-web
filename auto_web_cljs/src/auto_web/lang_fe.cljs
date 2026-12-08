(ns auto-web.lang-fe
  "Language strategy from the frontend"
  (:require
   [auto-web.local-storage :as wlocal-storage]))

(def default-lang "The language when nothing tells which one to show." :en)

(defn server-lang
  "The language the server wrote in the page with [[auto-web.page.builder/js-lang]], `nil` if none."
  []
  (some-> (.-varlang js/window)
          keyword))

(defn page-language
  "Returns the language, the first valid one in that order:

  * First, the one stored in the local storage
  * Then, the language the server wrote in the page (`window.varlang`)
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
