(ns auto-web.browser.runner
  "Runs the tests in the page that loads them, and gives their result to `test/browser/browser-tests.mjs` as
  `window.testResult`, once over."
  {:dev/always true}
  (:require
   [cljs.test       :as ct]
   [shadow.test     :as st]
   [shadow.test.env :as env]))

(defmethod ct/report [::ct/default :end-run-tests]
  [m]
  (set! (.-testResult js/window) (clj->js (select-keys m [:test :pass :fail :error]))))

(defn init
  []
  (enable-console-print!)
  (env/reset-test-data! (env/get-test-data))
  (st/run-all-tests (ct/empty-env) nil))
