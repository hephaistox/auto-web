(ns auto-web.middleware
  "Webserver middlewares"
  (:require
   [auto-core.log              :as core-log]
   [auto-web.http-request.lang :refer [default-be-strategy]]
   [auto-web.lang              :refer [possible-langs]]))

(defn- set-cookie
  "Sets a cookie on the response; the handler is wrapped in ring's `wrap-cookies`."
  [resp name value opts]
  (assoc-in resp [:cookies name] (merge {:value value} opts)))

(defn wrap-exception-handling
  "Handles exceptions that were thrown along the line, handles both sync and async requests.

  If the exception happen, `body-fn` is called with `http-request` and `e`."
  [handler body-fn]
  (fn
    ([http-request]
     (try (handler http-request)
          (catch Exception e
            (core-log/error-exception e "Fail in sync middleware.")
            (body-fn http-request e))
          (catch Error e
            (core-log/fatal-exception e "Fail in sync middleware.")
            (body-fn http-request e))))
    ([http-request respond raise]
     (try (handler http-request respond raise)
          (catch Exception e
            (core-log/error-exception e "Fail in async middleware.")
            (respond (body-fn http-request e)))
          (catch Error e
            (core-log/fatal-exception e "Fail in async middleware.")
            (respond (body-fn http-request e)))))))

(defn wrap-add-language
  "In the request, `:lang` is assigned with the `be-strategy`, among `langs` (default
  [[auto-web.lang/possible-langs]]).
  In the response, the `lang` cookie keeps that language on the visitor's side, with `Secure` and
  `SameSite=Lax` (socle REQ-SWB-004, REQ-LNG-014); it stays readable by scripts, being a display preference.

  See [[auto-web.http-request.lang/default-be-strategy]] to understand the default strategy applied."
  ([handler default-language] (wrap-add-language handler default-language default-be-strategy))
  ([handler default-language be-strategy]
   (wrap-add-language handler default-language be-strategy possible-langs))
  ([handler default-language be-strategy langs]
   (fn [http-request]
     (let [l (or (be-strategy http-request langs) default-language)]
       (-> http-request
           (assoc :lang l)
           handler
           (set-cookie :lang
                       (name l)
                       {:path "/"
                        :secure true
                        :same-site :lax}))))))
