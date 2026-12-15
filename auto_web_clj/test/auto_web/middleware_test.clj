(ns auto-web.middleware-test
  (:require
   [auto-web.http-request.lang :refer [default-be-strategy]]
   [auto-web.middleware        :as sut]
   [clojure.test               :refer [deftest is]]))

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

(deftest wrap-add-language-test
  (let [h (fn [req] {:lang (:lang req)})
        req {:headers {"accept-language" "pl,en;q=0.5"}}]
    (is (= :en (:lang ((sut/wrap-add-language h :fr) req)))
        "by default, auto-core's dictionary languages: polish is not one")
    (is (= :pl (:lang ((sut/wrap-add-language h :fr default-be-strategy #{:fr :en :pl}) req)))
        "an application passes its own languages")
    (let [cookie (get-in ((sut/wrap-add-language h :fr) req) [:cookies :lang])]
      (is (= {:value "en"
              :path "/"
              :secure true
              :same-site :lax}
             cookie)
          "the language is kept in a cookie, Secure and SameSite (E-11)"))))
