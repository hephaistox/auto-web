#!/usr/bin/env bb
;; `bb vulns`: fail when a dependency has a known vulnerability (socle:REQ-SEC-014, socle:REQ-MAJ-004).
;;
;; - Clojure: every Maven dependency, transitive, that auto-web hands to the sites (its sub-projects, the
;;   `:deps` of deps.edn), of every alias (ClojureScript, tests, tools) and of the bb tooling of bb.edn, is
;;   looked up in OSV.dev, which gathers the GitHub, NVD and ecosystem advisories; public, no token needed. A
;;   vulnerability in what the sites receive fails; one in a tool, never delivered, is reported as a warning, to
;;   be fixed by the next upgrade. A refused or failed request is tried again, 5 times in all, 5 s more apart
;;   each time (socle:REQ-CHD-011).
;; - npm: `npm audit`, over every package of package-lock.json.
;;
;; An advisory accepted after review goes in vulns-ignore.edn, with its reason: it is then reported, not
;; failed on.

(ns vulns
  (:require
   [babashka.http-client :as http]
   [babashka.process     :refer [shell]]
   [cheshire.core        :as json]
   [clojure.edn          :as edn]
   [clojure.string       :as str]
   [clojure.walk         :as walk]))

(def ignored (edn/read-string (slurp "vulns-ignore.edn")))

(def tool-aliases
  "The aliases of deps.edn whose dependencies are checked besides those the sites receive, each on its own."
  [:cljs-deps :clj-test-runner :antq :codox])

(defn- listed
  "{lib version} of the Maven dependencies `clojure -X:deps list` gives with `args`, in `dir`."
  [dir & args]
  (->> (:out (shell {:out :string
                     :dir dir}
                    (str/join " " (concat ["clojure -X:deps list"] args [":format :edn"]))))
       edn/read-string
       (keep (fn [[lib {:keys [mvn/version]}]] (when version [lib version])))))

(defn bb-deps
  "The Maven dependencies of the bb tooling (bb.edn), resolved in a folder of their own: a local dependency
  (after `bb local`) is given by its absolute path."
  []
  (let [dir (str (java.nio.file.Files/createTempDirectory "vulns-bb"
                                                          (make-array java.nio.file.attribute.FileAttribute 0)))
        deps (walk/postwalk (fn [x]
                              (if (and (map? x) (:local/root x))
                                (update x :local/root #(str (.getCanonicalFile (java.io.File. ^String %))))
                                x))
                            (edn/read-string (:out (shell {:out :string} "bb print-deps --format deps"))))]
    (spit (str dir "/deps.edn") (pr-str deps))
    (listed dir)))

(defn- named
  [deps]
  (set (map (fn [[lib version]] [(str (or (namespace lib) (name lib)) ":" (name lib)) version]) deps)))

(defn maven-deps
  "{:delivered #{[\"group:artifact\" version] ...}, :tools #{...}}: what the sites receive, and the
  dependencies of the aliases and of bb.edn that they do not."
  []
  (let [delivered (named (listed "."))
        tools (named (concat (mapcat #(listed "." (str ":aliases '[" % "]'")) tool-aliases) (bb-deps)))]
    {:delivered delivered
     :tools (apply disj tools delivered)}))

(defn- with-retries
  "`(f)`, tried again on an exception or a status other than 200, 5 times in all."
  [f]
  (loop [attempt 1]
    (let [r (try (f)
                 (catch Exception e
                   {:status nil
                    :error (ex-message e)}))]
      (if (or (= 200 (:status r)) (= 5 attempt))
        (if (= 200 (:status r))
          r
          (throw (ex-info "OSV.dev did not answer" (select-keys r [:status :error]))))
        (do (Thread/sleep (* 5000 attempt)) (recur (inc attempt)))))))

(defn osv-ids
  "For each dependency, the ids of the advisories OSV.dev knows for its version."
  [deps]
  (let [resp (with-retries #(http/post "https://api.osv.dev/v1/querybatch"
                                       {:throw false
                                        :headers {"Content-Type" "application/json"}
                                        :body (json/generate-string
                                               {:queries (for [[n v] deps]
                                                           {:package {:ecosystem "Maven"
                                                                      :name n}
                                                            :version v})})}))]
    (map (fn [dep {:strs [vulns]}] [dep (mapv #(get % "id") vulns)])
         deps
         (get (json/parse-string (:body resp)) "results"))))

(defn summary
  [id]
  (-> (with-retries #(http/get (str "https://api.osv.dev/v1/vulns/" id) {:throw false}))
      :body
      json/parse-string
      (get "summary")))

(let [{:keys [delivered tools]} (maven-deps)
      delivered? (set (map (fn [[n v]] (str n " " v)) delivered))
      deps (sort-by first (concat delivered tools))
      found (for [[[n v] ids] (osv-ids deps)
                  id ids]
              {:dep (str n " " v)
               :id id})
      {accepted true
       unaccepted false}
      (group-by #(contains? ignored (:id %)) found)
      {blocking true
       in-tools false}
      (group-by #(boolean (delivered? (:dep %))) unaccepted)]
  (println "Clojure:"
           (count delivered)
           "dependencies the sites receive and"
           (count tools)
           "of the tools checked against OSV.dev")
  (doseq [{:keys [dep id]} accepted] (println "  accepted" id "in" dep "-" (get ignored id)))
  (doseq [{:keys [dep id]} in-tools]
    (println (str "::warning::" id " in " dep ", a tool's (not delivered): " (summary id))))
  (doseq [{:keys [dep id]} blocking] (println "  VULNERABLE" id "in" dep "-" (summary id)))
  (println "npm:")
  (let [npm (shell {:continue true} "npm audit")]
    (when (or (seq blocking) (not (zero? (:exit npm))))
      (println "Known vulnerabilities: update the dependency, or accept the advisory in vulns-ignore.edn")
      (System/exit 1))))
(println "No known vulnerability")
