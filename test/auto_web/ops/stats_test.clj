(ns auto-web.ops.stats-test
  (:require
   [auto-web.ops.stats :as sut]
   [clojure.test       :refer [deftest is testing]]))

(def ^:private now 1764936000000)
(def ^:private today (sut/day now))

(deftest bot-test
  (is (sut/bot? "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"))
  (is (sut/bot? "curl/8.4.0"))
  (is (sut/bot? nil) "no User-Agent at all is a robot")
  (is (not (sut/bot?
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 Safari/605.1.15"))))

(deftest referrer-domain-test
  (is (= "google.com" (sut/referrer-domain "https://www.google.com/search?q=x" "example.fr")))
  (is (= "linkedin.com" (sut/referrer-domain "https://linkedin.com/in/someone/" "example.fr"))
      "only the domain: the rest of the address can say who the visitor is")
  (is (nil? (sut/referrer-domain "https://example.fr/fr/index.html" "example.fr"))
      "the site itself")
  (is (nil? (sut/referrer-domain "https://www.example.fr/" "example.fr")))
  (is (nil? (sut/referrer-domain "android-app://com.google" "example.fr"))))

(deftest a-flood-of-names-stays-bounded-test
  (with-redefs [sut/max-names 3]
    (let [m (reduce #(sut/add %1 today "js-error" %2 1) {} ["a" "b" "c" "d" "e"])]
      (is (= 4 (count m)) "3 names, then « (autres) »")
      (is (= 2 (get m [today "js-error" "(autres)"]))))))

(def ^:private opts
  {:counted-name #(if (#{"/fr/index.html"} %) % "(inconnu)")
   :page? #{"/fr/index.html"}
   :monitor? :monitor})

(deftest responses-are-counted-test
  (let [counts (atom {})
        rec #(sut/record! counts now opts %1 %2 5)
        browser {"user-agent" "Mozilla/5.0 (Macintosh) Safari/605.1.15"}]
    (rec {:uri "/fr/index.html"
          :headers (assoc browser "referer" "https://www.google.com/?q=x" "host" "example.fr")}
         200)
    (rec {:uri "/fr/index.html"
          :headers {"user-agent" "Googlebot/2.1"}}
         200)
    (rec {:uri "/fr/index.html"
          :headers browser
          :monitor true}
         200)
    (rec {:uri "/wp-login.php"
          :headers browser}
         404)
    (let [c #(get @counts [today %1 %2] 0)]
      (testing "a person's consultation, and where it came from"
        (is (= 1 (c "view" "/fr/index.html")))
        (is (= 1 (c "referrer" "google.com"))))
      (is (= 1 (c "bot" "/fr/index.html")) "a robot apart")
      (is (= 1 (c "vigie" "/fr/index.html")) "the monitor apart")
      (is (= 3 (c "req" "/fr/index.html")))
      (is (= 15 (c "ms" "/fr/index.html")))
      (is (= 1 (c "status" "(inconnu) 404")) "what a scanner asks for never becomes a name"))))

(deftest flush-keeps-what-the-storage-refused-test
  (let [counts (atom {[today "view" "/a"] 1})
        stored (atom nil)]
    (sut/flush! counts (fn [_] (throw (ex-info "down" {}))))
    (is (= {[today "view" "/a"] 1} @counts) "kept for the next minute")
    (sut/flush! counts #(reset! stored %))
    (is (= {[today "view" "/a"] 1} @stored))
    (is (= {} @counts))))

(deftest wrap-stats-test
  (let [seen (atom [])
        h (sut/wrap-stats (fn [_] {:status 200})
                          (fn [req status _] (swap! seen conj [(:uri req) status]))
                          #(= "/stats" (:uri %)))]
    (h {:uri "/a"})
    (h {:uri "/stats"})
    (is (= [["/a" 200]] @seen))))

(deftest the-maximum-of-names-is-a-setting-test
  (let [counts (atom {})]
    (doseq [n ["a" "b" "c"]] (sut/add! counts now "js-error" n 1 1))
    (is (= 2 (get @counts [today "js-error" "(autres)"])) "the first name, then « (autres) »")))

(deftest the-site-of-origin-is-counted-by-page-test
  (let [counts (atom {})]
    (sut/record! counts
                 now
                 opts
                 {:uri "/fr/index.html"
                  :headers {"user-agent" "Mozilla/5.0 (Macintosh) Safari/605.1.15"
                            "referer" "https://www.google.com/search?q=x"
                            "host" "example.fr"}}
                 200
                 5)
    (is (= 1 (get @counts [today "referrer" "google.com"])))
    (is (= 1 (get @counts [today "referrer-page" "/fr/index.html ← google.com"])))))

(deftest security-events-are-counted-by-page-or-entry-point-test
  (let [counts (atom {})]
    (sut/record-security! counts now opts :rate-limit {:uri "/fr/index.html"})
    (sut/record-security! counts now opts :honeypot {:uri "/wp-login.php"})
    (is (= 1 (get @counts [today "security" "rate-limit"])))
    (is (= 1 (get @counts [today "security-entry" "/fr/index.html — rate-limit"])))
    (is (= 1 (get @counts [today "security-entry" "(inconnu) — honeypot"]))
        "what a scanner asks for never becomes a name")))
