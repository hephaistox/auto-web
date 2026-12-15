(ns auto-web.components.lang
  "Language based components"
  #?(:cljs (:require
            [auto-web.local-storage :refer [set-ls!]])))

;; In the browser, a button keeping `l` in the local storage then calling `(on-lang-change l)`. Rendered by the
;; server, a link opening the page with `?lang=l`: no inline JavaScript (REQ-LNG-010, REQ-NFR-008).
#?(:cljs (defn- lang-button
           [on-lang-change l label]
           [:button.w3-button.w3-right {:on-click #(do (set-ls! :lang l)
                                                       (when on-lang-change (on-lang-change l)))}
            label])
   :clj (defn- lang-button
          [_on-lang-change l label]
          [:a.w3-button.w3-right {:href (str "?lang=" (name l))}
           label]))

(defn clang-bar
  "Displays all lang in `langs`, and highlight the `current-lang`. When a lang is actioned it is calling
  `(on-lang-change :pl)` to switch to polish language (in the browser; the server renders links)."
  ([current-lang langs] (clang-bar {} current-lang langs nil))
  ([opts current-lang langs on-lang-change]
   (reduce (fn [hiccup lang]
             (conj hiccup
                   (lang-button on-lang-change
                                lang
                                (if (= current-lang lang) [:u (name lang)] (name lang)))))
           [:div.w3-bar opts]
           (reverse langs))))
