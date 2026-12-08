(ns auto-web.http-request.url
  "Parts of the url of a request.

  Brought back from `auto-core.http.url`, removed from auto-core as the web is auto-web's.")

(defn extract-tld
  "The top level domain of `host`, e.g. `com` in `hephaistox.com` or `hephaistox.com:3000`; `nil` when there
  is none, as in `localhost:3000`."
  [host]
  (some->> host
           (re-find #".*(?:\.([a-zA-Z]\w{1,2}))(?::\d{1,4})?$")
           second))
