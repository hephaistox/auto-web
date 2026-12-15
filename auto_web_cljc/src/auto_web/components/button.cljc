(ns auto-web.components.button
  "Buttons"
  (:require
   [auto-web.components.link :refer [link-opts]]))

(defn- clink-button*
  [opts link text]
  [:a
   (-> opts
       (update :class #(str "w3-button w3-ripple " %))
       (merge (link-opts link)))
   text])

(defn clink-button
  "A link visually like a button, `opts` optional"
  ([link text] (clink-button* {} link text))
  ([opts link text] (clink-button* opts link text)))

(def ^{:arglists '([link text] [opts link text])} cbutton
  "Same as [[clink-button]], under its former name."
  clink-button)
