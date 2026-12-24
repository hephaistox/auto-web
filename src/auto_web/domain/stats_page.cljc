(ns auto-web.domain.stats-page
  "The page showing the counts of `auto-web.domain.counts` (socle:REQ-JRN-012), and the period it covers: a text built
  from the counts, the same on every platform. `auto-web.ops.stats-view` serves it."
  (:require
   [clojure.string :as str]))

(defn esc
  [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn totals
  "`{name count}` of `kind` over `counts`, all days together, largest first."
  [counts kind]
  (->> counts
       (filter (fn [[[_ k _] _]] (= k kind)))
       (reduce (fn [m [[_ _ n] v]] (update m n (fnil + 0) v)) {})
       (sort-by (comp - val))))

(defn- table
  [title head rows]
  (str "<h2>" (esc title)
       "</h2>" (if (empty? rows)
                 "<p>Rien encore.</p>"
                 (str "<table><thead><tr>"
                      (str/join (map #(str "<th scope=\"col\">" (esc %) "</th>") head))
                      "</tr></thead><tbody>"
                      (str/join (map (fn [row]
                                       (str "<tr>"
                                            (str/join (map #(str "<td>" (esc %) "</td>") row))
                                            "</tr>"))
                                     rows))
                      "</tbody></table>"))))

(def stylesheet
  "The style of the page, served apart: the content security policy of a site refuses a style in the page
  (socle:REQ-SWB-005). Each link of the period is at least 24 × 24 pixels (socle:REQ-AFF-011); the colours are the
  browser's, light or dark."
  (str
   ":root{color-scheme:light dark}"
   "body{background:Canvas;color:CanvasText;font-family:system-ui,sans-serif;margin:1rem;overflow-wrap:anywhere}"
   "nav a{display:inline-block;min-width:1.5rem;padding:.5rem .5rem .5rem 0}"
   "th,td{padding:.25rem 1rem .25rem 0;text-align:left}"))

(defn page
  "The view of `counts` over `days` days."
  [counts days]
  (let [reqs (into {} (totals counts "req"))
        ms (into {} (totals counts "ms"))
        by-day (->> counts
                    (filter (fn [[[_ k _] _]] (= k "view")))
                    (reduce (fn [m [[d _ _] v]] (update m d (fnil + 0) v)) {})
                    (sort-by key #(compare %2 %1)))]
    (str
     "<!DOCTYPE html><html lang=\"fr\"><head><meta charset=\"utf-8\">"
     "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
     "<meta name=\"robots\" content=\"noindex\"><title>Fréquentation</title>"
     "<link rel=\"stylesheet\" href=\"?format=css\"></head><body><main>"
     "<h1>Fréquentation des "
     days
     " derniers jours</h1>"
     "<p>Comptes anonymes, en heure UTC, mis à jour chaque minute.</p>"
     "<nav aria-label=\"Période\"><a href=\"?days=1\">1 jour</a> <a href=\"?days=7\">7 jours</a> "
     "<a href=\"?days=30\">30 jours</a> <a href=\"?days=365\">1 an</a></nav>"
     (table "Pages consultées par jour" ["Jour" "Consultations"] by-day)
     (table "Pages consultées" ["Page" "Consultations"] (take 50 (totals counts "view")))
     (table "Sites d'origine" ["Domaine" "Consultations"] (take 50 (totals counts "referrer")))
     (table "Sites d'origine par page"
            ["Page ← domaine" "Consultations"]
            (take 80 (totals counts "referrer-page")))
     (table "Robots" ["Page ou point d'entrée" "Requêtes"] (take 50 (totals counts "bot")))
     (table "Vigie (surveillance de l'exploitant)"
            ["Page ou point d'entrée" "Requêtes"]
            (take 50 (totals counts "vigie")))
     (table "Temps de réponse"
            ["Page ou point d'entrée" "Requêtes" "Temps moyen (ms)"]
            (for [[n c] (take 50 (sort-by (comp - val) reqs))] [n c (quot (get ms n 0) (max 1 c))]))
     (table "Codes de réponse"
            ["Page ou point d'entrée, code" "Réponses"]
            (take 80 (totals counts "status")))
     (table "Erreurs JavaScript" ["Page — message" "Fois"] (take 50 (totals counts "js-error")))
     (table "Événements de sécurité" ["Sorte" "Événements"] (take 50 (totals counts "security")))
     (table "Événements de sécurité par page ou point d'entrée"
            ["Page ou point d'entrée — sorte" "Événements"]
            (take 80 (totals counts "security-entry")))
     "</main></body></html>")))

(def default-days
  "The period of the view: `:default` when `?days=` is not given, at most `:max` days."
  {:default 30
   :max 366})

(defn days-asked
  "The period `?days=` asks for, 1 to `:max`, `:default` when not given ([[default-days]] unless given)."
  ([query-string] (days-asked query-string default-days))
  ([query-string days]
   (let [{:keys [default max]} (merge default-days days)]
     (-> (or (some->> query-string
                      (re-find #"(?:^|&)days=(\d{1,4})(?:&|$)")
                      second
                      parse-long)
             default)
         (clojure.core/max 1)
         (min max)))))

(defn valid-query?
  "Whether the query string of the view holds nothing but what it reads, once each: `days`, 1 to `:max`, and `format`,
  `json` or `css` (socle:REQ-SEC-004). `days` as in [[days-asked]]."
  [query-string days]
  (let [{:keys [max]} (merge default-days days)
        parameters (when-not (str/blank? query-string) (str/split query-string #"&" -1))
        names (map #(first (str/split % #"=" 2)) parameters)]
    (and (or (empty? names) (apply distinct? names))
         (every? (fn [parameter]
                   (or (contains? #{"format=json" "format=css"} parameter)
                       (when-let [[_ n] (re-matches #"days=(\d{1,4})" parameter)]
                         (<= 1 (parse-long n) max))))
                 parameters))))
