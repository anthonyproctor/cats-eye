// The setup page's own script, run with a small stand-in for the browser: node tools/test_setup_page.mjs
// 1.48: presses Remove PIN, checks what Save lineup sends with English only on, and the backup box on a TV that uses another hub.
import { readFileSync } from "node:fs";
import assert from "node:assert/strict";

const html = readFileSync(new URL("../app/src/main/assets/setup.html", import.meta.url), "utf8");
const script = html.match(/<script nonce="__NONCE__">([\s\S]*)<\/script>/)[1];

class Node_ {}
class El extends Node_ {
  constructor(tag) { super(); this.tag = tag; this.kids = []; this.on = {}; this.attrs = {}; this.dataset = {}; this.style = {}; this.value = ""; this.checked = false; this.disabled = false;
    const cls = new Set(); this.classList = { toggle: (c, on) => on ? cls.add(c) : cls.delete(c), has: c => cls.has(c) }; }
  get options() { return this.kids; }
  set textContent(t) { this.kids = [t]; }
  get textContent() { return this.kids.map(k => typeof k === "string" ? k : k.textContent).join(""); }
  append(k) { this.kids.push(k); }
  replaceChildren(...k) { this.kids = k; }
  setAttribute(k, v) { this.attrs[k] = v; if (k === "disabled") this.disabled = true; }
  addEventListener(e, f) { this.on[e] = f; }
  all() { return [this, ...this.kids.flatMap(k => k instanceof El ? k.all() : [])]; }
  querySelectorAll() { return []; }
  click() {}
}

async function page(state) {
  const byId = {}, actions = {}, sent = [];
  for (const [, id] of html.matchAll(/id="([A-Za-z0-9]+)"/g)) byId[id] = new El("x");
  for (const [, a, , arg] of html.matchAll(/data-action="([A-Za-z]+)"( data-arg="([a-z]+)")?/g)) { const e = new El("button"); e.dataset = { action: a, arg }; actions[a + (arg || "")] = e; }
  const document = { getElementById: id => byId[id], createElement: t => new El(t),
    querySelectorAll: q => q === "[data-action]" ? Object.values(actions) : q.startsWith("#tmdbKey") ? [byId.tmdbKey, actions.tmdbSave, actions.tmdbRemove] : [] };
  const fetch = async (url, o) => { if (o?.method === "POST") sent.push([url, JSON.parse(o.body)]); return { json: async () => ({ ok: true, state }) }; };
  new Function("document", "location", "fetch", "confirm", "setInterval", "setTimeout", "clearTimeout", "Node", "URL", "Blob", script)(
    document, { pathname: "/" }, fetch, () => true, () => 0, () => 0, () => 0, Node_, URL, Blob);
  const settle = () => new Promise(r => setImmediate(r)); await settle(); await settle();
  return { byId, sent, press: async e => { await e.on.click(); await settle(); await settle(); }, actions };
}

const state = (hub, extra = {}) => ({ device: "TV", logins: [], avatars: [], teams: [], allTeams: { "nfl.x": "X (NFL)" }, opensubtitles: {}, tmdb: true, tmdbFromHub: false, custom: "{}",
  profiles: [{ id: "a1", name: "Robin", pin: true, color: "#000000" }, { id: "b2", name: "Sam", pin: false, color: "#000000" }],
  hub: { mode: "NONE", status: "", found: [], devices: [], note: "", holdsLogins: true, ...hub },
  lineup: { only: "en", categories: [{ name: "KIDS", hidden: true, foreign: false }, { name: "FR | Cinema", hidden: false, foreign: true, lang: "fr" }] }, ...extra });

{ // Remove PIN: only beside someone who has one, and it sends an empty PIN for them.
  const p = await page(state({}));
  const b = p.byId.profileRows.all().filter(e => e.tag === "button" && e.textContent === "Remove PIN");
  assert.equal(b.length, 1); await p.press(b[0]);
  assert.deepEqual(p.sent.at(-1), ["/api/profiles/pin", { id: "a1", pin: "" }]);
}
{ // Save lineup: names hidden one at a time, never what English only hides. That one can't be ticked here.
  const p = await page(state({}));
  const boxes = p.byId.lineupList.all().filter(e => e.tag === "input");
  assert.deepEqual(boxes.map(e => [e.checked, e.disabled]), [[true, false], [true, true]]);
  await p.press(p.actions.saveLineup);
  assert.deepEqual(p.sent.at(-1), ["/api/lineup", { hidden: ["KIDS"], only: "en" }]);
  await p.press(p.actions.lineupPresetnone);
  assert.deepEqual(p.sent.at(-1), ["/api/lineup", { hidden: [], only: "", langs: [] }]);
}
{ // A TV that uses another hub: no logins in its backup, and the hub's TMDB key isn't offered for removal.
  const own = await page(state({})); assert.equal(own.byId.bkLogins.disabled, false); assert.equal(own.byId.bkHub.classList.has("hidden"), true);
  const p = await page(state({ mode: "CLIENT", holdsLogins: false }, { tmdbFromHub: true }));
  assert.equal(p.byId.bkLogins.disabled, true); assert.equal(p.byId.bkHub.classList.has("hidden"), false);
  assert.equal(p.actions.tmdbRemove.disabled, true);
}
console.log("setup page: ok");
