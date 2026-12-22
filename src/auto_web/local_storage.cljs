(ns auto-web.local-storage "Provide data persistance in local storage for clojurescript.")

(defn set-ls!
  "Set `key` in browser's localStorage to `val`, written as JSON. The keys of its maps are written with their
  namespace, `:user/theme` as `user/theme`, so [[get-ls]] reads them back; a keyword that is a value is read back as a
  text, JSON having none."
  [key val]
  (.setItem js/localStorage
            key
            (js/JSON.stringify (clj->js val :keyword-fn (fn [k] (subs (str k) 1))))))

(defn get-ls
  "Returns value of `key` from browser's localStorage."
  [key]
  (some-> (.getItem js/localStorage key)
          (js/JSON.parse)
          (js->clj :keywordize-keys true)))

(defn remove-item!
  "Remove the browser's localStorage value for the given `key`"
  [key]
  (.removeItem (.-localStorage js/window) key))

(comment
  (set-ls! "cooc"
           {:a 12
            :b "foo"})
  (get-ls "cooc")
  ;
)
