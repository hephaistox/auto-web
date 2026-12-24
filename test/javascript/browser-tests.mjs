// The tests of auto-web in a real Chrome (socle:REQ-BIB-002, socle:REQ-SWB-021): it starts the catalogue
// (env/catalogue), whose pages are served under the content security policy of a site, then
//   - runs the ClojureScript tests in the browser;
//   - uses each feature as a visitor would, and checks what happens, no violation of the policy being allowed.
//
//   node test/javascript/browser-tests.mjs [--audit]
//
// Run it by `bb browser-test`, which builds the pages first. With --audit, tools/audit.mjs then measures the pages of
// env/catalogue/audit.json, and a threshold not met is a failure. Needs Node 22+ and Chrome ($CHROME, or the usual places).
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const sleep = ms => new Promise(r => setTimeout(r, ms));
const chromePath = [
  process.env.CHROME,
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  "/usr/bin/google-chrome",
  "/usr/bin/google-chrome-stable",
  "/usr/bin/chromium",
  "/usr/bin/chromium-browser",
].find(p => p && existsSync(p));
if (!chromePath) {
  console.error("Chrome not found: give its path in $CHROME");
  process.exit(2);
}

const server = spawn("clojure", ["-M:catalogue", "0"], { stdio: ["ignore", "pipe", "inherit"], detached: true });
const profile = mkdtempSync(join(tmpdir(), "browser-tests-"));
let chrome;
let failures = 0;
function check(what, ok, detail = "") {
  if (!ok) failures++;
  console.log(`${ok ? "ok    " : "FAILED"} ${what}${ok ? "" : " " + detail}`);
}

async function until(f, ms = 15000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(50)) {
    const v = await f();
    if (v) return v;
  }
  return undefined;
}

// The address the catalogue says it listens on.
const baseUrl = await new Promise((resolve, reject) => {
  let out = "";
  server.stdout.on("data", d => {
    out += d;
    const m = /http:\/\/localhost:\d+/.exec(out);
    if (m) resolve(m[0]);
  });
  server.on("exit", code => reject(new Error(`the catalogue stopped (${code})`)));
}).catch(e => {
  console.error(e.message);
  process.exit(1);
});

async function openChrome() {
  chrome = spawn(
    chromePath,
    ["--headless=new", "--remote-debugging-port=0", "--no-sandbox", `--user-data-dir=${profile}`, "about:blank"],
    { stdio: "ignore" },
  );
  const portFile = join(profile, "DevToolsActivePort");
  await until(() => existsSync(portFile) && readFileSync(portFile, "utf8").includes("\n"));
  const port = readFileSync(portFile, "utf8").split("\n")[0];
  const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
  const ws = new WebSocket(targets.find(t => t.type === "page").webSocketDebuggerUrl);
  await new Promise(r => (ws.onopen = r));
  let id = 0;
  const pending = new Map();
  const tab = { requests: [], violations: [], console: [] };
  ws.onmessage = e => {
    const m = JSON.parse(e.data);
    if (pending.has(m.id)) {
      pending.get(m.id)(m.result ?? { error: m.error });
      pending.delete(m.id);
    }
    if (m.method === "Network.requestWillBeSent") tab.requests.push(m.params.request.url.replace(baseUrl, ""));
    if (m.method === "Audits.issueAdded" && m.params.issue.code === "ContentSecurityPolicyIssue")
      tab.violations.push(JSON.stringify(m.params.issue.details.contentSecurityPolicyIssueDetails));
    if (m.method === "Runtime.exceptionThrown") tab.console.push(m.params.exceptionDetails.exception?.description);
    if (m.method === "Runtime.consoleAPICalled") tab.console.push(m.params.args.map(a => a.value).join(" "));
  };
  tab.send = (method, params = {}) =>
    new Promise(r => {
      const i = ++id;
      pending.set(i, r);
      ws.send(JSON.stringify({ id: i, method, params }));
    });
  tab.eval = async expression =>
    (await tab.send("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true })).result?.value;
  tab.open = async path => {
    await tab.send("Page.navigate", { url: baseUrl + path });
    await until(() => tab.eval(`document.readyState === "complete" && location.href !== "about:blank"`));
  };
  tab.click = selector => tab.eval(`document.querySelector(${JSON.stringify(selector)}).click()`);
  for (const domain of ["Page", "Runtime", "Network", "Audits"]) await tab.send(domain + ".enable");
  return tab;
}

const counts = async () => (await (await fetch(baseUrl + "/stats/recues?format=json&days=1")).json()).counts;

async function unitTests(tab) {
  await tab.open("/tests/");
  const result = await until(() => tab.eval("window.testResult"), 30000);
  if (!result || result.fail || result.error) console.log(tab.console.join("\n"));
  check(
    `ClojureScript tests in the browser: ${JSON.stringify(result)}`,
    result && result.test > 0 && result.fail === 0 && result.error === 0,
  );
}

async function language(tab) {
  const path = () => tab.eval("location.pathname + location.search + location.hash");
  const go = async (lang, expected) => {
    await tab.click(`[data-lang=${lang}]`);
    await until(
      async () => (await path()) === expected && (await tab.eval("document.readyState")) === "complete",
      5000,
    );
    check(`choosing ${lang} leads to the same page in that language`, (await path()) === expected, await path());
  };
  await tab.send("Emulation.setUserAgentOverride", {
    userAgent: "Mozilla/5.0 Safari/605.1.15",
    acceptLanguage: "fr-FR,fr",
  });
  await tab.open("/fr/langue?a=1#top");
  await go("en", "/en/langue?a=1#top");
  check("a language that is not the browser's is kept", (await tab.eval("document.cookie")) === "lang=en");
  const { cookies } = await tab.send("Network.getCookies");
  check(
    "the cookie is Secure and SameSite=Lax",
    cookies.every(c => c.secure && c.sameSite === "Lax"),
    JSON.stringify(cookies),
  );
  await go("fr", "/fr/langue?a=1#top");
  check("the browser's own language keeps no cookie", (await tab.eval("document.cookie")) === "");
}

async function preferences(tab) {
  const choose = (list, value) =>
    tab.eval(`(() => { const s = document.querySelector("select[name=${list}]");
    s.value = "${value}"; s.dispatchEvent(new Event("change", { bubbles: true })); })()`);
  // Nothing while the page loads, its script not yet listening to the lists: the callers wait.
  const state = async () =>
    (await tab.eval(`document.readyState !== "complete" ? "" : location.pathname + " " + (document.documentElement.dataset.theme || "auto") + " " +
    getComputedStyle(document.documentElement).colorScheme`)) || "";
  const cookies = async () =>
    (await tab.send("Network.getCookies")).cookies
      .map(c => `${c.name}=${c.value}`)
      .sort()
      .join(" ");
  await tab.open("/fr/preferences");
  check("without a choice, the device's mode", (await state()) === "/fr/preferences auto light dark", await state());
  await choose("mode", "dark");
  check("a mode is applied at once, the page staying", (await state()) === "/fr/preferences dark dark", await state());
  check("and kept", await until(async () => (await cookies()) === "theme=dark", 5000), await cookies());
  await choose("lang", "en");
  await until(async () => (await state()) === "/en/preferences dark dark", 5000);
  check(
    "a language leads to the same page, its mode kept",
    (await state()) === "/en/preferences dark dark",
    await state(),
  );
  check("both choices are kept", (await cookies()) === "lang=en theme=dark", await cookies());
  await choose("lang", "fr");
  await until(async () => (await state()).startsWith("/fr/"), 5000);
  await choose("mode", "auto");
  check(
    "back to the defaults, no cookie stays",
    await until(async () => (await cookies()) === "", 5000),
    await cookies(),
  );
  await tab.send("Emulation.setScriptExecutionDisabled", { value: true });
  await tab.open("/fr/preferences");
  await tab.eval(`document.querySelector("select[name=mode]").value = "light"`);
  await tab.click("noscript button");
  await until(async () => (await state()) === "/fr/preferences light light", 5000);
  check(
    "without JavaScript, the button applies the choices",
    (await state()) === "/fr/preferences light light",
    await state(),
  );
  await tab.send("Emulation.setScriptExecutionDisabled", { value: false });
  await tab.send("Network.clearBrowserCookies");
}

async function storage(tab) {
  const visits = () => tab.eval("document.getElementById('visites').textContent");
  await tab.open("/stockage");
  check("nothing is stored at first", (await visits()) === "0");
  await tab.click("#compter");
  await tab.click("#compter");
  await tab.open("/stockage");
  check("a value is found again on the next page", (await visits()) === "2", await visits());
  await tab.click("#oublier");
  await tab.open("/stockage");
  check("a value removed is forgotten", (await visits()) === "0");
}

async function proof(tab) {
  await tab.open("/preuve");
  check("the solver is not loaded with the page", !tab.requests.includes("/js/proof-solver.js"));
  const answer = async uri => {
    await tab.click(`[data-send="${uri}"]`);
    return until(async () => {
      const v = await tab.eval("document.getElementById('reponse').textContent");
      return v !== "…" && v;
    });
  };
  const sent = uri => tab.requests.filter(r => r === uri).length;
  check("far from the limit, a request is served", (await answer("/envoi/libre")) === "200");
  check("without being sent twice", sent("/envoi/libre") === 1);
  check("near the limit, the proof asked is computed and accepted", (await answer("/envoi/preuve")) === "200");
  check("the request being sent again, once", sent("/envoi/preuve") === 2, String(sent("/envoi/preuve")));
  await answer("/envoi/refus");
  check("past the limit, a request is refused", (await answer("/envoi/refus")) === "429");
}

async function errors(tab) {
  await tab.open("/erreurs");
  // from the page's own timer: an error raised by the debugger is not told to the window
  await tab.click("#promesse");
  for (let i = 0; i < 5; i++) await tab.click("#erreur");
  const names =
    (await until(async () => {
      const found = (await counts()).filter(c => c.kind === "js-error");
      return found.reduce((n, c) => n + c.count, 0) >= 3 && found;
    }, 5000)) || [];
  await sleep(300);
  const received = (await counts()).filter(c => c.kind === "js-error").reduce((n, c) => n + c.count, 0);
  check(
    "an error of the page is reported",
    names.some(c => /^\/erreurs — .*Erreur du catalogue/.test(c.name)),
    JSON.stringify(names),
  );
  check(
    "a promise rejected too",
    names.some(c => /Rejet du catalogue/.test(c.name)),
    JSON.stringify(names),
  );
  check("at most 3 by page", received === 3, String(received));
}

async function statsView(tab) {
  await tab.send("Emulation.setDeviceMetricsOverride", {
    width: 320,
    height: 640,
    deviceScaleFactor: 1,
    mobile: false,
  });
  for (const page of ["/stats/exemple", "/stats/vide"]) {
    await tab.open(page);
    const small = await tab.eval(`[...document.querySelectorAll("a,button")].map(e => e.getBoundingClientRect())
      .filter(r => r.width < 24 || r.height < 24).length`);
    check(`${page}: each target is at least 24 × 24 pixels`, small === 0, String(small));
    check(
      `${page}: no horizontal scroll at 320 pixels`,
      await tab.eval("document.documentElement.scrollWidth <= document.documentElement.clientWidth"),
    );
  }
  await tab.send("Emulation.clearDeviceMetricsOverride");
  check("the view asks for its password", (await fetch(baseUrl + "/stats/refusee")).status === 401);
  check("without a password set, there is no view", (await fetch(baseUrl + "/stats/absente")).status === 404);
}

let tab;
try {
  tab = await openChrome();
  await unitTests(tab);
  tab.violations.length = 0;
  if (!process.env.ONLY_UNIT)
    for (const test of [language, preferences, storage, proof, errors, statsView]) await test(tab);
  await tab.open("/");
  await sleep(300);
  const reported = (await counts()).filter(c => c.kind === "security");
  check(
    "no page breaks the content security policy",
    tab.violations.length === 0 && reported.length === 0,
    [...tab.violations, JSON.stringify(reported)].join("\n"),
  );
  chrome.kill();
  if (process.argv.includes("--audit")) {
    const config = Object.assign(JSON.parse(readFileSync("env/catalogue/audit.json", "utf8")), { baseUrl });
    const configFile = join(profile, "audit.json");
    writeFileSync(configFile, JSON.stringify(config));
    const { status } = spawnSync(
      "node",
      ["tools/audit.mjs", configFile, "target/audit-report.json", "--fail-on-threshold"],
      { stdio: "inherit" },
    );
    check("accessibility and sobriety of the catalogue", status === 0);
  }
} catch (e) {
  failures++;
  console.error("The browser tests stopped: " + e.stack);
} finally {
  chrome?.kill();
  // the server and the JVM it started
  try {
    process.kill(-server.pid);
  } catch {
    /* already over */
  }
  await sleep(300);
  rmSync(profile, { recursive: true, force: true, maxRetries: 5 });
}
console.log(failures ? `${failures} failure(s)` : "All the browser tests passed");
process.exit(failures ? 1 : 0);
