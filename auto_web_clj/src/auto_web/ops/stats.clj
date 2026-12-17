(ns auto-web.ops.stats
  "Anonymous counts of what a site serves (socle:REQ-JRN-002, socle:REQ-JRW-001, socle:REQ-JRW-003, socle:REQ-JRW-004).

  Each response adds to a few counters of the day, `{[day kind name] n}`, kept in memory (an atom the
  application owns) and handed every minute to the application's storage (`flush!`): no visitor identifier,
  no address, no cookie, nothing that tells two visits apart.

  | kind       | name                         | counts                                             |
  |------------|------------------------------|----------------------------------------------------|
  | `view`     | page                         | pages a person consulted (a 2xx on a page)         |
  | `bot`      | page or entry point          | requests from a robot (by its User-Agent)          |
  | `vigie`    | page or entry point          | requests from the operator's own monitor           |
  | `req`      | page or entry point          | every request, robots included                     |
  | `ms`       | page or entry point          | the time they took, in milliseconds (for averages) |
  | `status`   | page or entry point + status | responses by status code                           |
  | `referrer` | domain                       | pages consulted coming from another site           |
  | `referrer-page` | page + domain           | the same, for each page                            |
  | `js-error` | page + message               | errors the visitors' browsers reported             |
  | `security` | kind of event                | security events (`record-security!`)               |
  | `security-entry` | page or entry point + kind | the same, for each page or entry point         |

  The application says what a name is (`:counted-name`): a page it publishes, one of its entry points, or one
  of a few groups — what a scanner asks for must never become a name."
  (:require
   [auto-core.log  :as core-log]
   [clojure.string :as str])
  (:import (java.time Instant ZoneOffset)))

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
  (str (.toLocalDate (.atOffset (Instant/ofEpochMilli ms) ZoneOffset/UTC))))

(defn add
  "`m` with `n` added to the counter `[day kind name]`; past `max` counters ([[max-names]] by default), a new
  one goes to `(autres)`. The name is cut to 255 characters. Pure."
  ([m day kind name n] (add m day kind name n max-names))
  ([m day kind name n max]
   (let [k [day kind (subs name 0 (min 255 (count name)))]
         k (if (or (contains? m k) (< (count m) max)) k (assoc k 2 "(autres)"))]
     (update m k (fnil + 0) n))))

(defn add!
  "Add `n` to the counter `[kind name]` of the day of `now`, in the atom `counts`, at most `max` counters
  ([[max-names]] by default)."
  ([counts now kind name n] (add! counts now kind name n max-names))
  ([counts now kind name n max] (swap! counts add (day now) kind name n max)))

(defn record!
  "Count one response to `req`, of `status`, that took `ms`, in `counts` at `now`. `opts`: `:counted-name`
  `(fn [uri])`, `:page?` `(fn [uri])` (a page a person consults), `:monitor?` `(fn [req])` (the operator's
  own monitor, counted apart), `:max-names`. The site of origin of a page consulted is counted for the whole
  site and for the page (socle:REQ-JRW-001)."
  [counts
   now
   {:keys [counted-name page? monitor? max-names]
    :or {max-names max-names}}
   {:keys [uri headers]
    :as req}
   status
   ms]
  (let [name (counted-name uri)
        add #(add! counts now %1 %2 (or %3 1) max-names)]
    (add "req" name nil)
    (add "ms" name ms)
    (add "status" (str name " " status) nil)
    (cond
      (and monitor? (monitor? req)) (add "vigie" name nil)
      (bot? (get headers "user-agent")) (add "bot" name nil)
      (and (page? uri) (<= 200 status 299))
      (do (add "view" name nil)
          (some-> (referrer-domain (get headers "referer") (get headers "host"))
                  (#(do (add "referrer" % nil) (add "referrer-page" (str name " ← " %) nil)))))))
  nil)

(defn record-security!
  "Count a security event of `kind` caused by `req`, in `counts` at `now`: by kind, and by page or entry point
  (socle:REQ-JRN-012), named by `:counted-name` as the responses are. `opts` are those of [[record!]]; a
  tracker of `auto-web.ops.security-events` calls it from its `:on-event!`."
  [counts
   now
   {:keys [counted-name max-names]
    :or {max-names max-names}}
   kind
   {:keys [uri]}]
  (add! counts now "security" (clojure.core/name kind) 1 max-names)
  (add! counts
        now
        "security-entry" (str (counted-name uri) " — " (clojure.core/name kind))
        1 max-names)
  nil)

(defn wrap-stats
  "Count every response with `record` `(fn [req status ms])`, but those `skip?` `(fn [req])` says not to
  (the reserved view itself). A failure to count is logged, never the request's."
  [handler record skip?]
  (fn [req]
    (let [start (System/nanoTime)
          resp (handler req)]
      (when-not (skip? req)
        (try (record req (or (:status resp) 404) (quot (- (System/nanoTime) start) 1000000))
             (catch Exception e (core-log/warn (str "stats: not counted: " (.getName (class e)))))))
      resp)))

(defn flush!
  "Hand the counts kept in `counts` to `store!` `(fn [{[day kind name] n}])`, and forget them; put them back
  if `store!` throws, for the next flush."
  [counts store!]
  (let [[taken _] (reset-vals! counts {})]
    (when (seq taken)
      (try (store! taken)
           (catch Exception e
             (swap! counts #(merge-with + % taken))
             (core-log/warn (str "stats: not stored, kept for the next minute: "
                                 (.getName (class e)))))))))
