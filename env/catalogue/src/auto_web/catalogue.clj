(ns auto-web.catalogue
  "The demonstration catalogue (socle:REQ-BWB-001): each web feature of auto-web in each of its significant states, on
  a server of its own, no site needed.

      clojure -M:catalogue [port]

  Its pages are served under the content security policy the socle asks of a site (socle:REQ-SWB-005): what shows here
  works there. `test/javascript/browser-tests.mjs` drives them in a real Chrome. It listens on this machine only, and is not
  delivered."
  (:require
   [auto-web.domain.js-errors         :as js-errors]
   [auto-web.http-request.lang        :as http-lang]
   [auto-web.http-request.preferences :as preferences]
   [auto-web.middleware               :as middleware]
   [auto-web.middleware.rate-limits   :as rate-limits]
   [auto-web.ops.csp-report           :as csp-report]
   [auto-web.ops.stats                :as stats]
   [auto-web.ops.stats-view           :as stats-view]
   [clojure.java.io                   :as io]
   [clojure.string                    :as str]
   [jsonista.core                     :as json])
  (:import (com.sun.net.httpserver HttpExchange HttpHandler HttpServer)
           (java.net InetAddress InetSocketAddress URLDecoder)
           (java.time LocalDate ZoneOffset)
           (java.util.concurrent Executors)))

(def content-security-policy
  "Everything from the site itself, nothing inline."
  (str
   "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; "
   "form-action 'self'; frame-ancestors 'none'; base-uri 'none'; report-uri /csp-report"))

;; ---------------------------------------------------------------------------
;; Pages
;; ---------------------------------------------------------------------------

(defn- page
  [lang title & body]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (str "<!DOCTYPE html><html lang=\""
              lang
              "\"><head><meta charset=\"utf-8\">"
              "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>"
              title
              " — auto-web</title><script src=\"/js/errors.js\"></script>"
              "<link rel=\"stylesheet\" href=\"/catalogue.css\">"
              "</head><body><main><h1>"
              title
              "</h1>"
              (str/join body)
              "</main></body></html>")})

(def ^:private back "<p><a href=\"/\">Retour au catalogue</a></p>")

(def entries
  "The catalogue: what each address shows."
  [["/stats/exemple" "Vue des comptes, avec des données"]
   ["/stats/vide" "Vue des comptes, sans donnée"]
   ["/stats/refusee" "Vue des comptes, mot de passe demandé (401)"]
   ["/stats/absente" "Vue des comptes, sans mot de passe défini (404)"]
   ["/fr/langue" "Choix de la langue"]
   ["/fr/preferences" "Choix de la langue et du mode d'affichage, dans deux listes"]
   ["/stockage" "Stockage local"]
   ["/preuve" "Preuve de calcul près d'une limite, et refus au-delà"]
   ["/erreurs" "Remontée des erreurs JavaScript"]
   ["/scripts" "Page sans rien d'autre que les scripts livrés, telle que l'audit la mesure"]])

(defn- index
  [_req]
  (page "fr"
        "Catalogue de démonstration"
        "<ul>"
        (str/join (for [[uri label] entries] (str "<li><a href=\"" uri "\">" label "</a></li>")))
        "</ul>"))

(def ^:private ui "<script src=\"/ui/main.js\" defer></script>")

(defn- language
  [{:keys [lang]}]
  (page (name lang)
        ({:fr "Choix de la langue"
          :en "Choice of the language"}
         lang)
        (when (= :en lang) "<p>This page is in English.</p>")
        (when (= :fr lang) "<p>Cette page est en français.</p>")
        "<button type=\"button\" data-lang=\"fr\" lang=\"fr\">Français</button>"
        "<button type=\"button\" data-lang=\"en\" lang=\"en\">English</button>"
        "<p lang=\"fr\"><a href=\"/\">Retour au catalogue</a></p>" ui))

(defn- with-cookies
  "The cookies of the request, as ring's `wrap-cookies` reads them."
  [req]
  (assoc req
         :cookies
         (into {}
               (for [[_ k v] (re-seq #"([^=;\s]+)=([^;]*)" (get-in req [:headers "cookie"] ""))]
                 [k {:value v}]))))

(defn- preferences-page
  [{:keys [lang uri]
    :as req}]
  (let [mode (preferences/visitor-mode (with-cookies req))]
    (update (page (name lang)
                  ({:fr "Langue et mode d'affichage"
                    :en "Language and display mode"}
                   lang)
                  (preferences/controls {:path uri
                                         :lang lang
                                         :mode mode
                                         :langs [:fr :en]})
                  "<p lang=\"fr\"><a href=\"/\">Retour au catalogue</a></p>"
                  "<script src=\"/js/preferences.js\" defer></script>")
            :body str/replace-first
            "<html" (str "<html" (preferences/theme-attribute mode)))))

(def ^:private choose
  "The choices of the page above; the cookies are written as ring's `wrap-cookies` does, one header for both."
  (let [h (preferences/handler {:langs [:fr :en]
                                :default-lang :fr})]
    (fn [{:keys [body]
          :as req}]
      (let [form (into {}
                       (for [[_ k v] (re-seq #"([^=&]+)=([^&]*)" (slurp body))]
                         [k (URLDecoder/decode ^String v "UTF-8")]))
            response (h (assoc req :form-params form))]
        (assoc-in response
         [:headers "Set-Cookie"]
         (for [[k {:keys [value max-age]}] (:cookies response)]
           (str k "=" value "; Path=/; Max-Age=" max-age "; Secure; SameSite=Lax")))))))

(defn- storage
  [_req]
  (page "fr"
        "Stockage local"
        "<p>Visites gardées par ce navigateur : <output id=\"visites\"></output></p>"
        "<button type=\"button\" id=\"compter\">Compter une visite</button>"
        "<button type=\"button\" id=\"oublier\">Oublier</button>"
        back
        ui))

(defn- proof
  [_req]
  (page
   "fr" "Preuve de calcul"
   "<p>Chaque bouton envoie une requête par <code>fetchWithProof</code>.</p>"
   "<button type=\"button\" data-send=\"/envoi/libre\">Loin de la limite</button>"
   "<button type=\"button\" data-send=\"/envoi/preuve\">Près de la limite : preuve demandée</button>"
   "<button type=\"button\" data-send=\"/envoi/refus\">Au-delà de la limite : refus</button>"
   "<p>Réponse : <output id=\"reponse\"></output></p>" back
   "<script src=\"/js/proof.js\" defer></script>" ui))

(defn- errors
  [_req]
  (page
   "fr"
   "Erreurs JavaScript"
   "<button type=\"button\" id=\"erreur\">Provoquer une erreur</button>"
   "<button type=\"button\" id=\"promesse\">Provoquer un rejet de promesse</button>"
   "<p>Les erreurs reçues par le serveur sont dans <a href=\"/stats/recues\">la vue des comptes</a>.</p>"
   back
   ui))

;; no style nor script of the catalogue: what the audit measures here is what a site loads from auto-web
(def ^:private scripts
  (constantly
   {:status 200
    :headers {"Content-Type" "text/html; charset=utf-8"}
    :body
    (str
     "<!DOCTYPE html><html lang=\"fr\"><head><meta charset=\"utf-8\">"
     "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Scripts livrés — auto-web</title>"
     "<script src=\"/js/errors.js\"></script></head><body><main><h1>Scripts livrés</h1></main>"
     "<script src=\"/js/proof.js\" defer></script></body></html>")}))

;; ---------------------------------------------------------------------------
;; Counts
;; ---------------------------------------------------------------------------

(defn- example-counts
  "Counts of the last days, of every kind."
  [days]
  (into {}
        (for [i (range (min days 14))
              :let [day (str (.minusDays (LocalDate/now ZoneOffset/UTC) i))]
              [kind name n] [["view" "/fr/index.html" (+ 40 i)]
                             ["view" "/en/index.html" (+ 12 i)]
                             ["req" "/fr/index.html" (+ 60 i)]
                             ["ms" "/fr/index.html" (* 7 (+ 60 i))]
                             ["bot" "/fr/index.html" 9]
                             ["vigie" "/health" 1440]
                             ["status" "/fr/index.html 200" (+ 60 i)]
                             ["referrer" "example.org" 3]
                             ["referrer-page" "/fr/index.html ← example.org" 3]
                             ["js-error" "/fr/index.html — x is not defined" 1]
                             ["security" "rate-limit" 2]
                             ["security-entry" "/contact — rate-limit" 2]]]
          [[day kind name] n])))

(def ^:private received
  "The errors and the violations the pages of the catalogue reported."
  (atom {}))

(defn- count! [kind name] (stats/add! received (System/currentTimeMillis) kind name 1))

(def ^:private password "catalogue")

(defn- view
  "The view of the counts, the password typed already."
  [counts]
  (let [h (stats-view/handler {:password (constantly password)
                               :counts counts})]
    (fn [req] (h (assoc-in req [:headers "authorization"] "Basic OmNhdGFsb2d1ZQ==")))))

(defn- js-error
  [{:keys [body]}]
  (count! "js-error"
          (js-errors/error-name (fn [uri] (if (= "/erreurs" uri) uri "(autre page)"))
                                (json/read-value (slurp body))))
  {:status 204
   :headers {}})

(def ^:private violations
  (csp-report/handler {:event! (fn [kind _req detail]
                                 (count! "security" (str (name kind) " " detail)))}))

;; ---------------------------------------------------------------------------
;; Limits
;; ---------------------------------------------------------------------------

(defn- limited
  "A handler answering 200 behind one rule."
  [rule]
  (rate-limits/wrap-rate-limits (constantly {:status 200
                                             :headers {"Content-Type" "text/plain; charset=utf-8"}
                                             :body "servie"})
                                [(merge {:name :catalogue
                                         :window-ms 60000}
                                        rule)]
                                {:difficulty 12}))

;; ---------------------------------------------------------------------------
;; Server
;; ---------------------------------------------------------------------------

(defn- file
  "The file or the resource `source`, 404 when there is none."
  [content-type source]
  (fn [_req]
    (if (and source (or (not (instance? java.io.File source)) (.exists ^java.io.File source)))
      {:status 200
       :headers {"Content-Type" content-type}
       :body (slurp source)}
      {:status 404
       :headers {}})))

(def ^:private javascript "text/javascript; charset=utf-8")

(def ^:private routes
  "The handler of each address. `/ui` and `/tests` are what shadow-cljs built."
  (merge
   {"/" index
    "/catalogue.css" (file "text/css; charset=utf-8" (io/resource "catalogue/catalogue.css"))
    "/stockage" storage
    "/preuve" proof
    "/erreurs" errors
    "/preferences" choose
    "/scripts" scripts
    "/js-error" js-error
    "/csp-report" violations
    "/envoi/libre" (limited {:max 1000000})
    "/envoi/preuve" (limited {:max 1000000
                              :slow-from 0
                              :proof-from 0})
    ;; one request a minute for everyone: the second is refused
    "/envoi/refus" (limited {:max 1
                             :scope :global
                             :slow-from 1})
    "/stats/exemple" (view example-counts)
    "/stats/vide" (view (constantly {}))
    "/stats/recues" (view (fn [_days] @received))
    "/stats/refusee" (stats-view/handler {:password (constantly password)
                                          :counts (constantly {})})
    "/stats/absente" (stats-view/handler {:password (constantly nil)
                                          :counts (constantly {})})
    "/ui/main.js" (file javascript (io/file "target/catalogue/ui/main.js"))
    "/tests/"
    (constantly
     {:status 200
      :headers {"Content-Type" "text/html; charset=utf-8"}
      :body
      "<!DOCTYPE html><html lang=\"fr\"><head><meta charset=\"utf-8\"><title>Tests</title></head><body><script type=\"module\" src=\"/tests/js/test.js\"></script></body></html>"})
    "/tests/js/test.js" (file javascript (io/file "target/catalogue/tests/js/test.js"))}
   (into {}
         (for [f ["errors.js" "preferences.js" "proof.js" "proof-solver.js"]]
           [(str "/js/" f) (file javascript (io/resource (str "auto_web/js/" f)))]))))

(def ^:private not-found
  (constantly {:status 404
               :headers {}}))

(def ^:private in-a-language
  (middleware/wrap-lang-in-path (fn [req]
                                  (case (second (re-matches #"/(?:fr|en)/(.*)" (:uri req)))
                                    "langue" (language req)
                                    "preferences" (preferences-page req)
                                    (not-found req)))
                                {:langs #{:fr :en}
                                 :not-found not-found}))

(defn app
  "The catalogue: a request to its response, under the content security policy."
  [{:keys [uri]
    :as req}]
  (let [h (or (get routes uri)
              (if (http-lang/request-path-lang req #{:fr :en}) in-a-language not-found))]
    (-> (h req)
        (assoc-in [:headers "Content-Security-Policy"] content-security-policy)
        (assoc-in [:headers "X-Content-Type-Options"] "nosniff"))))

(defn- request
  [^HttpExchange exchange]
  (let [uri (.getRequestURI exchange)]
    {:request-method (keyword (str/lower-case (.getRequestMethod exchange)))
     :uri (.getRawPath uri)
     :query-string (.getRawQuery uri)
     :remote-addr (.getHostAddress (.getAddress (.getRemoteAddress exchange)))
     :headers (into {}
                    (map (fn [[k v]] [(str/lower-case k) (str/join "," v)]))
                    (.getRequestHeaders exchange))
     :body (.getRequestBody exchange)}))

(defn- respond!
  [^HttpExchange exchange {:keys [status headers body]}]
  (with-open [exchange exchange]
    (doseq [[k v] headers v (if (string? v) [v] v)] (.add (.getResponseHeaders exchange) k v))
    (let [bytes (.getBytes (str body) "UTF-8")]
      (.sendResponseHeaders exchange status (if (zero? (alength bytes)) -1 (alength bytes)))
      (when (pos? (alength bytes)) (.write (.getResponseBody exchange) bytes)))))

(defn start!
  "Serves the catalogue on `port` of this machine, a free one for 0. Returns the server."
  ^HttpServer [port]
  (doto (HttpServer/create (InetSocketAddress. (InetAddress/getLoopbackAddress) (int port)) 0)
    (.setExecutor (Executors/newCachedThreadPool))
    (.createContext "/"
                    (reify
                     HttpHandler
                       (handle [_ exchange]
                         (respond! exchange
                                   (try (app (request exchange))
                                        (catch Exception e
                                          (println "Error:" (.getName (class e)))
                                          {:status 500
                                           :headers {}}))))))
    .start))

(defn -main
  [& [port]]
  (let [server (start! (parse-long (or port "9606")))]
    (println (str "Catalogue on http://localhost:" (.getPort (.getAddress server))))))
