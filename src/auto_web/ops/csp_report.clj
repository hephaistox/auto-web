(ns auto-web.ops.csp-report
  "Where browsers send the violations of the Content-Security-Policy (socle:REQ-JRW-002).

  A report is written by the browser but anyone can forge one. It is read against a closed schema (
  socle:REQ-SEC-004): a field the formats do not have, or of another type, refuses the whole report. What is kept of
  it for the log is not its content (socle:REQ-JRN-004): the name of the directive, the site of what was
  blocked and the path of the page, each cut to a closed list of characters.

  The site routes `POST` on its report address (the `report-uri` and `report-to` of its policy) to
  [[handler]], behind its rate limits (socle:REQ-SEC-007)."
  (:require
   [auto-core.schema           :as core-schema]
   [auto-web.domain.csp-report :as csp-report]
   [clojure.java.io            :as io]
   [jsonista.core              :as json]))

(def default-max-chars
  "A report is a few hundred characters: anything beyond this is not read, by default."
  (* 8 1024))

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
  reports only ([[auto-web.domain.csp-report/other-reports-only?]]) is answered 204, with no event.
  Checked here, once: an invalid option throws."
  [{:keys [event! max-chars]
    :or {max-chars default-max-chars}
    :as opts}]
  (core-schema/validated [:map
                          [:event! ifn?]
                          [:max-chars {:optional true}
                           pos-int?]]
                         opts
                         "Options of the handler of violation reports are invalid")
  (fn [req]
    (let [body (some-> (:body req)
                       (read-at-most max-chars))
          readable (and body (<= (count body) max-chars))
          data (when readable (try (json/read-value body) (catch Exception _ nil)))
          found (csp-report/reports data)
          ignored (and (not found) (csp-report/other-reports-only? data))]
      (cond
        found (doseq [{:keys [directive blocked page]} found]
                (event! :csp-violation req (str directive " " (or blocked "?") " " (or page "?"))))
        ignored nil
        :else (event! :invalid-input req "csp-report"))
      {:status (if (or found ignored) 204 400)
       :headers {}})))
