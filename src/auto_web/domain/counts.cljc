(ns auto-web.domain.counts
  "The anonymous counts of a site, `{[day kind name] n}` (socle:REQ-JRN-002, socle:REQ-JRW-001, socle:REQ-JRW-003):
  what a response or a security event adds to them, the same on every platform. `auto-web.ops.stats` keeps them for a
  server, and lists the kinds."
  (:require
   [clojure.string :as str])
  #?(:clj (:import (java.time Instant ZoneOffset))))

(def max-names
  "Distinct counters kept in memory between two flushes, by default; beyond, a new one is counted as
  `(autres)`. The application sets its own with `:max-names`."
  5000)

(def ^:private bot-re
  #"(?i)bot|crawl|spider|slurp|scrape|fetch|monitor|curl|wget|python|java/|go-http|okhttp|axios|headless|lighthouse|preview|facebookexternalhit|embedly|whatsapp")

(defn bot?
  "Whether a User-Agent is a robot's: one that names itself so, or a tool rather than a browser. No
  User-Agent at all is a robot too."
  [user-agent]
  (or (str/blank? user-agent) (boolean (re-find bot-re user-agent))))

(defn referrer-domain
  "The domain of `referer` when it is another site's, without `www.`; nil for the site itself or an
  unreadable value. Only the domain is kept: the rest of the address can say who the visitor is."
  [referer host]
  (when-let [[_ domain] (and referer (re-find #"^https?://([^/:?#]+)" referer))]
    (let [domain (str/replace (str/lower-case domain) #"^www\." "")
          own (some-> host
                      str/lower-case
                      (str/replace #":\d+$" "")
                      (str/replace #"^www\." ""))]
      (when (and (not= domain own) (re-matches #"[a-z0-9.-]{1,100}" domain)) domain))))

(defn day
  "The day of `ms`, in UTC, as `yyyy-mm-dd`."
  [ms]
  #?(:clj (str (.toLocalDate (.atOffset (Instant/ofEpochMilli ms) ZoneOffset/UTC)))
     :cljs (subs (.toISOString (js/Date. ms)) 0 10)))

(defn add
  "`m` with `n` added to the counter `[day kind name]`; past `max` counters ([[max-names]] by default), a new
  one goes to `(autres)`. The name is cut to 255 characters. Pure."
  ([m day kind name n] (add m day kind name n max-names))
  ([m day kind name n max]
   (let [k [day kind (subs name 0 (min 255 (count name)))]
         k (if (or (contains? m k) (< (count m) max)) k (assoc k 2 "(autres)"))]
     (update m k (fnil + 0) n))))

(defn response-counts
  "What the response to a request adds to the counts, `[[kind name n]]`: `status` in `ms` milliseconds. `opts`:
  `:counted-name` `(fn [uri])`, `:page?` `(fn [uri])` (a page a person consults), `:monitor?` `(fn [req])` (the
  operator's own monitor, counted apart). The site of origin of a page consulted is counted for the whole site and for
  the page (socle:REQ-JRW-001)."
  [{:keys [counted-name page? monitor?]}
   {:keys [uri headers]
    :as req}
   status
   ms]
  (let [name (counted-name uri)
        domain (referrer-domain (get headers "referer") (get headers "host"))]
    (into [["req" name 1] ["ms" name (or ms 1)] ["status" (str name " " status) 1]]
          (cond
            (and monitor? (monitor? req)) [["vigie" name 1]]
            (bot? (get headers "user-agent")) [["bot" name 1]]
            (and (page? uri) (<= 200 status 299))
            (cond-> [["view" name 1]]
              domain (conj ["referrer" domain 1] ["referrer-page" (str name " ← " domain) 1]))))))

(defn security-counts
  "What a security event of `kind` on `uri` adds to the counts, `[[kind name n]]`: by kind, and by page or entry point
  (socle:REQ-JRN-012), named by `counted-name` as the responses are."
  [counted-name kind uri]
  [["security" (name kind) 1] ["security-entry" (str (counted-name uri) " — " (name kind)) 1]])
