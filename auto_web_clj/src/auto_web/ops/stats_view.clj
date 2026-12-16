(ns auto-web.ops.stats-view
  "The reserved view of the counts (socle REQ-JRN-012), of `auto-web.ops.stats`.

  The view asks for a password, the browser's own prompt (HTTP Basic): a password manager remembers it, and
  there is nothing else to sign in to. The name typed with it does not matter. Without a password set, the
  view does not exist (404). A wrong password goes to `:on-bad-password` (a security event), and the rate
  limits bound the attempts. `?days=n` (1 to 366, 30 by default) picks the period, `format=json` gives the
  counts to a program."
  (:require
   [clojure.string :as str]
   [jsonista.core  :as json])
  (:import (java.nio.charset StandardCharsets)
           (java.security MessageDigest)
           (java.util Base64)))

(defn authorized?
  "Whether the request's Basic credentials carry `expected`, compared in constant time."
  [req expected]
  (let [given (some->> (get-in req [:headers "authorization"])
                       (re-find #"^Basic\s+(\S+)$")
                       second
                       (#(try (String. (.decode (Base64/getDecoder) ^String %)
                                       StandardCharsets/UTF_8)
                              (catch Exception _ nil))))
        given-password (some-> given
                               (str/replace #"^[^:]*:" ""))]
    (boolean (and given-password
                  expected
                  (MessageDigest/isEqual (.getBytes ^String given-password StandardCharsets/UTF_8)
                                         (.getBytes ^String expected StandardCharsets/UTF_8))))))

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
     "<meta name=\"robots\" content=\"noindex\"><title>Fréquentation</title></head><body>"
     "<h1>Fréquentation des "
     days
     " derniers jours</h1>"
     "<p>Comptes anonymes, en heure UTC, mis à jour chaque minute. <a href=\"?days=1\">1 jour</a> · "
     "<a href=\"?days=7\">7 jours</a> · <a href=\"?days=30\">30 jours</a> · <a href=\"?days=365\">1 an</a></p>"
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
     "</body></html>")))

(defn counts-json
  "The counts as JSON, for a program (the vigie): one entry per day, kind and name."
  [counts days]
  (json/write-value-as-string {"days" days
                               "counts" (vec (for [[[d k n] c] (sort counts)]
                                               {"day" d
                                                "kind" k
                                                "name" n
                                                "count" c}))}))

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

(defn handler
  "The view. `:password` `(fn [])` the expected password, nil: no view, the site's `:not-found` `(fn [req])`
  answers, in the visitor's language (socle REQ-LAN-006), a bare 404 by default; `:counts` `(fn [days])` the
  counts of the last `days` days; `:days` the period, see [[default-days]]; `:on-bad-password` `(fn [req])`;
  `:realm`, the name the browser's prompt shows."
  [{:keys [password counts on-bad-password realm not-found days]
    :or {not-found (constantly {:status 404
                                :headers {}})}}]
  (fn [req]
    (let [expected (password)]
      (cond
        (str/blank? expected) (not-found req)
        (not (authorized? req expected))
        (do (when (and on-bad-password (get-in req [:headers "authorization"]))
              (on-bad-password req))
            {:status 401
             :headers {"WWW-Authenticate"
                       (str "Basic realm=\"" (or realm "Stats") "\", charset=\"UTF-8\"")
                       "Content-Type" "text/plain; charset=utf-8"
                       "Cache-Control" "no-store"}
             :body "Authentication required"})
        :else (let [days (days-asked (:query-string req) days)
                    json? (re-find #"(?:^|&)format=json(?:&|$)" (str (:query-string req)))]
                {:status 200
                 :headers {"Content-Type"
                           (if json? "application/json; charset=utf-8" "text/html; charset=utf-8")
                           "Cache-Control" "no-store"
                           "X-Robots-Tag" "noindex"}
                 :body ((if json? counts-json page) (counts days) days)})))))
