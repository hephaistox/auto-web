(ns auto-web.secret
  "Comparing what a request gives with the secret that opens a reserved access: a password, a token, a signature."
  (:require
   [clojure.string :as str])
  (:import (java.nio.charset StandardCharsets)
           (java.security MessageDigest)))

(defn same?
  "Whether `given`, received with a request, is the secret `expected`, compared in constant time: how long it takes says
  nothing of the characters that are right (socle:REQ-SEC-023). Never when no secret is set, `expected` nil or
  blank, whatever is given: a forgotten setting must not open what it protects (socle:REQ-SEC-024). The caller then
  answers as for an address that does not exist."
  [given expected]
  (boolean (and (string? given)
                (string? expected)
                (not (str/blank? expected))
                (MessageDigest/isEqual (.getBytes ^String given StandardCharsets/UTF_8)
                                       (.getBytes ^String expected StandardCharsets/UTF_8)))))
