(ns auto-web.ops.csp-report
  "Where browsers send the violations of the Content-Security-Policy (socle:REQ-JRW-002).

  A report is written by the browser but anyone can forge one. It is read against a closed schema (
  socle:REQ-SEC-004): a field the formats do not have, or of another type, refuses the whole report. What is kept of
  it for the log is not its content (socle:REQ-JRN-004): the name of the directive, the site of what was
  blocked and the path of the page, each cut to a closed list of characters.

  The site routes `POST` on its report address (the `report-uri` and `report-to` of its policy) to
  [[handler]], behind its rate limits (socle:REQ-SEC-007)."
  (:require
   [clojure.java.io :as io]
   [clojure.string  :as str]
   [jsonista.core   :as json]))

(def default-max-chars
  "A report is a few hundred characters: anything beyond this is not read, by default."
  (* 8 1024))

(def ^:private max-text-chars 4096)

(defn- text? [v] (or (nil? v) (and (string? v) (<= (count v) max-text-chars))))

(defn- int-or-nil? [v] (or (nil? v) (integer? v)))

(def report-uri-fields
  "The fields of a report of the `report-uri` format, `{\"csp-report\": {...}}`, CSP level 2 and 3, and their
  type."
  {"document-uri" text?
   "referrer" text?
   "blocked-uri" text?
   "effective-directive" text?
   "violated-directive" text?
   "original-policy" text?
   "disposition" text?
   "status-code" int-or-nil?
   "script-sample" text?
   "source-file" text?
   "line-number" int-or-nil?
   "column-number" int-or-nil?})

(def reporting-api-fields
  "The fields of the body of a `csp-violation` report of the Reporting API, and their type."
  {"documentURL" text?
   "referrer" text?
   "blockedURL" text?
   "effectiveDirective" text?
   "originalPolicy" text?
   "sourceFile" text?
   "sample" text?
   "disposition" text?
   "statusCode" int-or-nil?
   "lineNumber" int-or-nil?
   "columnNumber" int-or-nil?})

(def ^:private reporting-api-envelope
  {"type" string?
   "age" int-or-nil?
   "url" text?
   "user_agent" text?
   "body" map?})

(defn closed?
  "Whether `m` is a map whose keys are all among `fields`, `{key valid?}`, each value valid, and which holds
  every key of `required`."
  ([m fields] (closed? m fields #{}))
  ([m fields required]
   (and (map? m)
        (every? (fn [[k v]] (when-let [valid? (get fields k)] (valid? v))) m)
        (every? #(contains? m %) required))))

(defn- report-uri?
  [data]
  (and (closed? data {"csp-report" map?} #{"csp-report"})
       (closed? (get data "csp-report") report-uri-fields)))

(defn- reporting-api?
  [data]
  (and (sequential? data)
       (<= 1 (count data) 20)
       (every? #(and (closed? % reporting-api-envelope #{"type" "body"})
                     (closed? (get % "body") reporting-api-fields))
               data)))

(defn directive
  "The name of a directive, `script-src-elem`, as the policy writes them; nil for anything else."
  [v]
  (some->> v
           str
           (re-find #"^[a-z]+(?:-[a-z]+){0,3}")))

(defn blocked-site
  "What was blocked, as the kind of thing (`inline`, `eval`, `data`…) or the site it came from (scheme and
  host), never its whole address: a path or a parameter may carry anything."
  [v]
  (let [s (str/lower-case (str v))]
    (or (re-matches #"[a-z-]{1,30}" s)
        (re-find #"^[a-z][a-z0-9+.-]{0,15}://[a-z0-9.-]{1,100}" s)
        (some->> (re-find #"^([a-z][a-z0-9+.-]{0,15}):" s)
                 second))))

(defn page-path
  "The path of the page a report names, without its parameters, when it is made of the characters the
  site's own addresses use; nil otherwise."
  [v]
  (some->> v
           str
           (re-find #"^(?:[a-z]+://[^/?#]*)?(/[A-Za-z0-9._/-]{0,100})(?:[?#].*)?$")
           second))

(defn- kept
  [m]
  (let [v {:directive (directive (or (get m "effective-directive")
                                     (get m "effectiveDirective")
                                     (get m "violated-directive")))
           :blocked (blocked-site (or (get m "blocked-uri") (get m "blockedURL")))
           :page (page-path (or (get m "document-uri") (get m "documentURL")))}]
    ;; a report that names no directive says nothing: it is not one
    (when (:directive v) v)))

(defn reports
  "The violations a body carries, each as `{:directive :blocked :page}`: the `report-uri` format or the
  Reporting API one. Nil when the body is neither, carries a field they do not have, or names no
  directive."
  [body]
  (let [data (try (json/read-value body) (catch Exception _ nil))]
    (cond
      (report-uri? data) (some-> (kept (get data "csp-report"))
                                 vector)
      (reporting-api? data) (->> data
                                 (filter #(= "csp-violation" (get % "type")))
                                 (keep #(kept (get % "body")))
                                 seq)
      :else nil)))

(defn other-reports-only?
  "Whether `body` is a Reporting API batch whose reports are all of another type than `csp-violation`: the
  browser sends a site's other reports to the same address, they are no violation and no attack. Only their
  envelope is read against the schema: their body, whose fields depend on their type, is never read nor
  logged."
  [body]
  (let [data (try (json/read-value body) (catch Exception _ nil))]
    (boolean (and (sequential? data)
                  (<= 1 (count data) 20)
                  (every? #(and (closed? % reporting-api-envelope #{"type" "body"})
                                (not= "csp-violation" (get % "type")))
                          data)))))

(defn- read-at-most
  "The first `n` characters of `body`, or `n + 1` when it is longer: what follows is never read."
  [body n]
  (with-open [r (io/reader body :encoding "UTF-8")]
    (let [buf (char-array (inc n))]
      (loop [off 0]
        (let [k (if (< off (alength buf)) (.read r buf off (- (alength buf) off)) -1)]
          (if (neg? k) (String. buf 0 off) (recur (+ off k))))))))

(defn handler
  "The handler of the reports: each violation is a security event `:csp-violation`, with the directive, what
  was blocked and the page, through `:event!` `(fn [kind req detail])`; a body that is not a report, or longer
  than `:max-chars` ([[default-max-chars]] by default), is an `:invalid-input` event and a 400; a batch of other
  reports only ([[other-reports-only?]]) is answered 204, with no event."
  [{:keys [event! max-chars]
    :or {max-chars default-max-chars}}]
  (fn [req]
    (let [body (some-> (:body req)
                       (read-at-most max-chars))
          readable (and body (<= (count body) max-chars))
          found (when readable (reports body))
          ignored (and readable (not found) (other-reports-only? body))]
      (cond
        found (doseq [{:keys [directive blocked page]} found]
                (event! :csp-violation req (str directive " " (or blocked "?") " " (or page "?"))))
        ignored nil
        :else (event! :invalid-input req "csp-report"))
      {:status (if (or found ignored) 204 400)
       :headers {}})))
