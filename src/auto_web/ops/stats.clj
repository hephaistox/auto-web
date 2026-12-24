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
   [auto-core.log          :as core-log]
   [auto-core.schema       :as core-schema]
   [auto-web.domain.counts :as counts]
   [auto-web.middleware    :as middleware]))

(defn add!
  "Add `n` to the counter `[kind name]` of the day of `now`, in the atom `counts`, at most `max` counters
  ([[auto-web.domain.counts/max-names]] by default)."
  ([counts now kind name n] (add! counts now kind name n counts/max-names))
  ([counts now kind name n max] (swap! counts counts/add (counts/day now) kind name n max)))

(defn record!
  "Count one response to `req`, of `status`, that took `ms`, in `counts` at `now`. `opts` are those of
  [[auto-web.domain.counts/response-counts]], and `:max-names`."
  [counts
   now
   {:keys [max-names]
    :or {max-names counts/max-names}
    :as opts}
   req
   status
   ms]
  (doseq [[kind name n] (counts/response-counts opts req status ms)]
    (add! counts now kind name n max-names)))

(defn record-security!
  "Count a security event of `kind` caused by `req`, in `counts` at `now`
  ([[auto-web.domain.counts/security-counts]]). `opts` are those of [[record!]]; a tracker of
  `auto-web.ops.security-events` calls it from its `:on-event!`."
  [counts
   now
   {:keys [counted-name max-names]
    :or {max-names counts/max-names}}
   kind
   {:keys [uri]}]
  (doseq [[kind name n] (counts/security-counts counted-name kind uri)]
    (add! counts now kind name n max-names)))

(defn wrap-stats
  "Count every response with `record` `(fn [req status ms])`, but those `skip?` `(fn [req])` says not to
  (the reserved view itself). A failure to count is logged, never the request's."
  [handler record skip?]
  (core-schema/validated [:map [:handler ifn?] [:record ifn?] [:skip? ifn?]]
                         {:handler handler
                          :record record
                          :skip? skip?}
                         "Parameters of wrap-stats are invalid")
  (fn [req]
    (let [start (System/nanoTime)
          resp (handler req)]
      (when-not (skip? req)
        (try (record req (or (:status resp) 404) (quot (- (System/nanoTime) start) 1000000))
             (catch Exception e
               (core-log/warn (str "stats: not counted: " (middleware/exception-trace e))))))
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
                                 (middleware/exception-trace e))))))))
