(ns auto-web.delivery-test
  "What auto-web delivers to the sites, in the jar of each: its code and the files listed in the README."
  (:require
   [clojure.java.io :as io]
   [clojure.test    :refer [deftest is]]))

(defn- resource-files
  "The files of the server's resources, relative to their directory, Finder files left out."
  []
  (let [root (io/file "resources")]
    (->> (file-seq root)
         (filter #(.isFile ^java.io.File %))
         (remove #(= ".DS_Store" (.getName ^java.io.File %)))
         (map #(str (.relativize (.toPath root) (.toPath ^java.io.File %))))
         set)))

(deftest delivered-resources-test
  (is (= #{"auto_web/js/proof.js" "auto_web/js/proof-solver.js" "auto_web/js/errors.js"
           "auto_web/js/preferences.js"}
         (resource-files))
      "Only the scripts the sites copy: no journal configuration, no test file, no unused asset"))
