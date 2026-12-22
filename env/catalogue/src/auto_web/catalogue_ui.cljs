(ns auto-web.catalogue-ui
  "What the pages of the catalogue do in the browser, with auto-web's own functions."
  (:require
   [auto-web.lang-fe       :as lang-fe]
   [auto-web.local-storage :as local-storage]))

(defn- on-click!
  [selector f]
  (doseq [element (array-seq (.querySelectorAll js/document selector))]
    (.addEventListener element "click" #(f element))))

(defn- show!
  [id text]
  (when-let [element (.getElementById js/document id)] (set! (.-textContent element) (str text))))

(defn- show-visits! [] (show! "visites" (:nombre (local-storage/get-ls "catalogue") 0)))

(defn- send!
  "Sends a request through `proof.js` and shows the status of its answer."
  [button]
  (show! "reponse" "…")
  (-> (js/window.fetchWithProof (.getAttribute button "data-send") #js {:method "POST"})
      (.then #(show! "reponse" (.-status %)))))

(defn init
  []
  (show-visits!)
  (on-click! "[data-lang]"
             #(lang-fe/choose-lang! (keyword (.getAttribute % "data-lang")) #{:fr :en} :fr))
  (on-click! "#compter"
             (fn [_]
               (local-storage/set-ls! "catalogue"
                                      {:nombre (inc (:nombre (local-storage/get-ls "catalogue")
                                                             0))})
               (show-visits!)))
  (on-click! "#oublier" (fn [_] (local-storage/remove-item! "catalogue") (show-visits!)))
  (on-click! "[data-send]" send!)
  (on-click! "#erreur" (fn [_] (throw (js/Error. "Erreur du catalogue"))))
  (on-click! "#promesse" (fn [_] (js/Promise.reject (js/Error. "Rejet du catalogue")))))
