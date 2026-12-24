(ns auto-web.ops.stats-view
  "The reserved view of the counts (socle:REQ-JRN-012), of `auto-web.ops.stats`.

  The view asks for a password, the browser's own prompt (HTTP Basic): a password manager remembers it, and
  there is nothing else to sign in to. The name typed with it does not matter. Without a password set, the
  view does not exist (404). A wrong password goes to `:on-bad-password` (a security event), and the rate
  limits bound the attempts. `?days=n` (1 to 366, 30 by default) picks the period, `format=json` gives the
  counts to a program, `format=css` the page's style; any other parameter or value is refused, 400
  (socle:REQ-SEC-004)."
  (:require
   [auto-core.schema           :as core-schema]
   [auto-web.domain.stats-page :as stats-page]
   [auto-web.secret            :as secret]
   [clojure.string             :as str]
   [jsonista.core              :as json])
  (:import (java.nio.charset StandardCharsets)
           (java.util Base64)))

(defn authorized?
  "Whether the request's Basic credentials carry `expected`, compared in constant time; never when no
  password is set (`auto-web.secret/same?`)."
  [req expected]
  (let [given (some->> (get-in req [:headers "authorization"])
                       (re-find #"^Basic\s+(\S+)$")
                       second
                       (#(try (String. (.decode (Base64/getDecoder) ^String %)
                                       StandardCharsets/UTF_8)
                              (catch Exception _ nil))))
        given-password (some-> given
                               (str/replace #"^[^:]*:" ""))]
    (secret/same? given-password expected)))

(defn counts-json
  "The counts as JSON, for a program (the vigie): one entry per day, kind and name."
  [counts days]
  (json/write-value-as-string {"days" days
                               "counts" (vec (for [[[d k n] c] (sort counts)]
                                               {"day" d
                                                "kind" k
                                                "name" n
                                                "count" c}))}))

(def ^:private handler-schema
  [:map
   [:password ifn?]
   [:counts ifn?]
   [:days {:optional true}
    [:maybe
     [:map
      [:default {:optional true}
       pos-int?]
      [:max {:optional true}
       pos-int?]]]]
   [:on-bad-password {:optional true}
    [:maybe ifn?]]
   ;; copied in a header, between quotes
   [:realm {:optional true}
    [:maybe [:re #"^[^\"\\\r\n]*$"]]]
   [:not-found {:optional true}
    ifn?]])

(defn- asked-format
  [query-string]
  (some->> query-string
           (re-find #"(?:^|&)format=(json|css)(?:&|$)")
           second))

(defn handler
  "The view. `:password` `(fn [])` the expected password, nil: no view, the site's `:not-found` `(fn [req])`
  answers, in the visitor's language (socle:REQ-LAN-006), a bare 404 by default; `:counts` `(fn [days])` the
  counts of the last `days` days; `:days` the period, see [[auto-web.domain.stats-page/default-days]]; `:on-bad-password` `(fn [req])`;
  `:realm`, the name the browser's prompt shows. Checked here, once: an invalid one
  throws."
  [{:keys [password counts on-bad-password realm not-found days]
    :or {not-found (constantly {:status 404
                                :headers {}})}
    :as opts}]
  (core-schema/validated handler-schema opts "Options of the view of the counts are invalid")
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
        (not (stats-page/valid-query? (:query-string req) days))
        {:status 400
         :headers {"Content-Type" "text/plain; charset=utf-8"
                   "Cache-Control" "no-store"}
         :body "Unknown parameter or value"}
        :else (let [days (stats-page/days-asked (:query-string req) days)
                    [content-type body] (case (asked-format (:query-string req))
                                          "json" ["application/json"
                                                  (counts-json (counts days) days)]
                                          "css" ["text/css" stats-page/stylesheet]
                                          ["text/html" (stats-page/page (counts days) days)])]
                {:status 200
                 :headers {"Content-Type" (str content-type "; charset=utf-8")
                           "Cache-Control" "no-store"
                           "X-Robots-Tag" "noindex"}
                 :body body})))))
