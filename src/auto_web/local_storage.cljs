(ns auto-web.local-storage "Provide data persistance in local storage for clojurescript.")

(defn set-ls!
  "Set `key` in browser's localStorage to `val`, written as JSON. The keys of its maps are written with their
  namespace, `:user/theme` as `user/theme`, so [[get-ls]] reads them back; a keyword that is a value is read back as a
  text, JSON having none."
  [key val]
  (.setItem js/localStorage
            key
            (js/JSON.stringify (clj->js val :keyword-fn (fn [k] (subs (str k) 1))))))

(defn- read-json
  "The data of `x`, parsed from JSON, the keys of its maps as keywords. Not `js->clj`: compiled, it takes for one of its
  own types an object whose key is the short name the compiler gave to a mark of these types, `{\"v\": -1}` for instance,
  and fails."
  [x]
  (cond
    (array? x) (mapv read-json x)
    (and (some? x) (identical? "object" (js* "typeof ~{}" x)))
    (into {} (map (fn [k] [(keyword k) (read-json (unchecked-get x k))])) (js-keys x))
    :else x))

(defn get-ls
  "Returns value of `key` from browser's localStorage."
  [key]
  (some-> (.getItem js/localStorage key)
          (js/JSON.parse)
          read-json))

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
