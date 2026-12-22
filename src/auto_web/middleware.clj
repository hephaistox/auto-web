(ns auto-web.middleware
  "Webserver middlewares"
  (:require
   [auto-core.log              :as core-log]
   [auto-core.schema           :as core-schema]
   [auto-web.http-request.lang :as http-lang]
   [auto-web.lang              :as    lang
                               :refer [possible-langs]]
   [clojure.string             :as str]))

(defn exception-trace
  "What a log may tell of the exception `e`: its class and its stack, those of its causes too, never their
  messages, which may carry data of the request (socle:REQ-JRN-004)."
  [^Throwable e]
  (->> (iterate #(.getCause ^Throwable %) e)
       (take-while some?)
       (take 5)
       (map (fn [^Throwable t]
              (str (.getName (class t))
                   (apply str (map #(str "\n  at " %) (take 30 (.getStackTrace t)))))))
       (str/join "\nCaused by: ")))

(defn wrap-exception-handling
  "Handles exceptions that were thrown along the line, handles both sync and async requests.

  If the exception happen, it is logged by its class and its stack, never its message (socle:REQ-JRN-004),
  and `body-fn` is called with `http-request` and `e`."
  [handler body-fn]
  (fn
    ([http-request]
     (try (handler http-request)
          (catch Exception e
            (core-log/error (str "Fail in sync middleware: " (exception-trace e)))
            (body-fn http-request e))
          (catch Error e
            (core-log/fatal (str "Fail in sync middleware: " (exception-trace e)))
            (body-fn http-request e))))
    ([http-request respond raise]
     (try (handler http-request respond raise)
          (catch Exception e
            (core-log/error (str "Fail in async middleware: " (exception-trace e)))
            (respond (body-fn http-request e)))
          (catch Error e
            (core-log/fatal (str "Fail in async middleware: " (exception-trace e)))
            (respond (body-fn http-request e)))))))

(defn wrap-lang-in-path
  "For the pages of a site: a request whose path names one of `:langs` (default
  [[auto-web.lang/possible-langs]]) reaches `handler` with that language under `:lang`; any other is redirected
  to the same page in the visitor's language, `:default-lang` (default [[auto-web.lang/default-lang]]) when
  nothing tells (socle:REQ-LAN-001, socle:REQ-LAN-002), or answered by `:not-found`, a handler, when its address
  holds a character a redirection must not copy (socle:REQ-LAN-005).

  No cookie is set: the `lang` cookie keeps only a choice the visitor made, see
  [[auto-web.http-request.lang/lang-cookie]]. The options are checked here, once: an invalid one throws."
  [handler
   {:keys [langs default-lang not-found]
    :or {langs possible-langs
         default-lang lang/default-lang
         not-found (constantly {:status 404})}
    :as opts}]
  (core-schema/validated [:map
                          [:langs {:optional true}
                           [:or [:set :keyword] [:sequential :keyword]]]
                          [:default-lang {:optional true}
                           :keyword]
                          [:not-found {:optional true}
                           ifn?]]
                         opts
                         "Options of wrap-lang-in-path are invalid")
  (fn [http-request]
    (if-let [l (http-lang/request-path-lang http-request langs)]
      (handler (assoc http-request :lang l))
      (or (http-lang/lang-redirect http-request langs default-lang) (not-found http-request)))))
