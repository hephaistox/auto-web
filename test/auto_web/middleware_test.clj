(ns auto-web.middleware-test
  (:require
   [auto-web.middleware :as sut]
   [clojure.string      :as str]
   [clojure.test        :refer [deftest is]]))

(deftest wrap-exception-handling-test
  (is (= {:ret true} ((sut/wrap-exception-handling (fn [_] {:ret true}) nil) {:lost true}))
      "A sync handler without exception returns its response")
  (is (= {:ret true}
         ((sut/wrap-exception-handling (fn [_ _ _] {:ret true}) nil) {:lost true} nil nil))
      "An async handler without exception returns its response")
  (is (= {:error :page}
         ((sut/wrap-exception-handling (fn [_] (throw (ex-info "Arg" {})))
                                       (fn [_ _e] {:error :page}))
          {:lost true}))
      "A sync handler with an exception returns the error page")
  (is (= {:error :page}
         ((sut/wrap-exception-handling (fn [_ _ _] (throw (ex-info "Arg" {})))
                                       (fn [_ _] {:error :page}))
          {:lost true}
          identity
          identity))
      "An async handler with errors returns the error page"))

(deftest wrap-lang-in-path-test
  (let [h (fn [req] {:lang (:lang req)})
        not-found (fn [_]
                    {:status 404
                     :body "introuvable"})]
    (is (= {:lang :en} ((sut/wrap-lang-in-path h {}) {:uri "/en/about"}))
        "a path naming a language reaches the handler with it")
    (is (= {:lang :pl} ((sut/wrap-lang-in-path h {:langs #{:fr :pl}}) {:uri "/pl/"}))
        "an application passes its own languages")
    (is (= "/en/about"
           (get-in ((sut/wrap-lang-in-path h {})
                    {:uri "/about"
                     :headers {"accept-language" "en"}})
                   [:headers "Location"]))
        "a path naming no language is redirected to the visitor's")
    (is (= "/en/"
           (get-in ((sut/wrap-lang-in-path h {:default-lang :en}) {:uri "/"})
                   [:headers "Location"]))
        "the application's default language when nothing tells")
    (is (= {:status 404
            :body "introuvable"}
           ((sut/wrap-lang-in-path h {:not-found not-found}) {:uri "/a\r\nb"}))
        "an address a redirection must not copy is not found")
    (is (nil? (:cookies ((sut/wrap-lang-in-path h {})
                         {:uri "/about"
                          :headers {"accept-language" "en"}})))
        "no cookie is set")))

(deftest exception-trace-test
  (let [trace (sut/exception-trace (ex-info "secret=abc user@example.com"
                                            {:password "x"}
                                            (IllegalStateException. "token=xyz")))]
    (is (str/starts-with? trace "clojure.lang.ExceptionInfo\n  at "))
    (is (str/includes? trace "Caused by: java.lang.IllegalStateException"))
    (is (not (re-find #"secret|example\.com|token|password" trace))
        "the class and the stack, never a message nor data")))
