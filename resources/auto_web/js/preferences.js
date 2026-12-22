// The lists of auto-web.http-request.preferences without their button: a display mode is applied at once and sent to the
// server, which keeps it; a language leads to the same page in that language (socle:REQ-AFF-001, socle:REQ-TRC-002).
// Without JavaScript, the button of the form does both. Copied into each site by `bb copy` (ext_src.edn): change it in
// auto-web.
document.querySelectorAll("form.preferences").forEach(function (form) {
  form.addEventListener("change", function (event) {
    var root = document.documentElement;
    if (event.target.name === "lang") return form.submit();
    if (event.target.value === "auto") root.removeAttribute("data-theme");
    else root.setAttribute("data-theme", event.target.value);
    fetch(form.action, { method: "POST", body: new URLSearchParams(new FormData(form)), redirect: "manual" });
  });
});
