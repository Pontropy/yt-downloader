// Run with node tests/lyrics.test.cjs. Execute the actual UI closure with fake Tauri I/O.
const { test } = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const code = fs.readFileSync(require.resolve("../ui/app.js"), "utf8");
const A = {id:"a", path:"A/song.mp3", filename:"song.mp3", title:"Song", artist:"Singer", is_local:true};
const B = {...A, id:"b", path:"B/song.mp3"};
const result = text => ({source:"local", raw_lrc:text, lines:[]});

function setup() {
  const elements = new Map(), pending = [], saves = [];
  function get(id) {
    if (!elements.has(id)) {
      const flags = new Set();
      elements.set(id, {value:"", textContent:"", style:{},pause(){},setAttribute(){},removeAttribute(){},load(){},addEventListener(type, cb){ this[type] = cb; },
        classList:{add:k=>flags.add(k), remove:k=>flags.delete(k), contains:k=>flags.has(k),
          toggle:(k,on)=>on ? flags.add(k) : flags.delete(k)}});
    }
    return elements.get(id);
  }
  function invoke(cmd, args) {
    if (cmd === "fetch_track_lyrics") {
      return new Promise((resolve,reject) => pending.push({args,resolve,reject}));
    }
    if (cmd === "save_track_lyrics") saves.push(args);
    return Promise.resolve(true);
  }
  const ctx = {window:{__TAURI__:{core:{invoke},event:{}}},document:{getElementById:get},console};
  const handlers = code.slice(code.indexOf("// Lyrics Modal +"), code.indexOf("// EQ Modal"));
  vm.runInNewContext(code.slice(0,code.indexOf('document.addEventListener("DOMContentLoaded"')) +
    handlers + '\nshowToast=()=>{}; window.api={open:openLyricsForTrack, reconcile:reconcileLocalQueueWithLibrary,' +
    'bind:t=>{currentEditTrackPath=currentPlPickTrackPath=t.path;currentEditIdentity=currentPickIdentity=t.file_identity;},editPath:()=>currentEditTrackPath,pick:()=>currentPlPickTrackPath,queue:()=>musicQueue, seed:q=>{musicQueue=q;musicIdx=-1;prevMusicLibCount=q.length;}};})();',ctx);
  const api = ctx.window.api;
  return {...api, get, pending, saves, edit:()=>get("btn-lyrics-edit-toggle").click(),
    save:()=>get("btn-lyrics-save").click(), field:get("lyrics-editor-textarea")};
}

test("deletion never redirects a queue entry or an editor draft to a lookalike", async () => {
  const t=setup();
  t.seed([A,B]);
  const load=t.open(A);
  t.pending[0].resolve(result("A"));
  await load;
  t.edit();
  t.field.value="draft A";
  t.reconcile([B]);
  assert.equal(t.queue().length,1);
  void t.save();
  assert.equal(t.saves.length,0);
  assert.equal(t.field.value,"draft A");
});

test("unique metadata or filename cannot substitute a deleted track", () => {
  for (const other of [B,{...B,title:"Different"},{...B,filename:"other.mp3"}]) {
    const t=setup();
    t.seed([A]);
    t.reconcile([other]);
    assert.equal(t.queue().length,0);
  }
});

test("ordinary refresh keeps the request, move restarts it, late old response is ignored", async () => {
  const t=setup();
  const first=t.open(A);
  t.reconcile([{...A,cover_url:"cover"}]);
  assert.equal(t.pending.length,1);
  t.reconcile([B],{[A.path]:B.path});
  assert.equal(t.pending.length,2);
  assert.equal(t.pending[1].args.filePath,B.path);
  t.pending[1].resolve(result("new"));
  await new Promise(setImmediate);
  t.pending[0].resolve(result("stale"));
  await first;
  assert.doesNotMatch(t.get("lyrics-status-badge").textContent,/Поиск/);
  t.edit();
  assert.equal(t.field.value,"new");
});

test("confirmed move preserves a draft during an outstanding request", async () => {
  const t=setup();
  const first=t.open(A);
  t.edit();
  t.field.value="draft";
  t.field.input();
  t.reconcile([B],{[A.path]:B.path});
  t.pending[0].resolve(result("old"));
  await first;
  assert.equal(t.field.value,"draft");
  assert.doesNotMatch(t.get("lyrics-status-badge").textContent,/Поиск/);
  void t.save();
  assert.equal(t.saves[0].filePath,B.path);
  assert.equal(t.saves[0].rawLrc,"draft");
});

test("editing while LRCLIB finishes cannot leave a permanent search or replace a draft", async () => {
  for (const failed of [false,true]) {
    const t=setup();
    const first=t.open(A);
    t.edit();
    t.field.value="unsaved A";
    t.field.input();
    if (failed) t.pending[0].reject(new Error("offline"));
    else t.pending[0].resolve(result("network"));
    await first;
    assert.doesNotMatch(t.get("lyrics-status-badge").textContent,/Поиск/);
    t.edit();
    t.edit();
    assert.equal(t.field.value,"unsaved A");
  }
});

test("replaced file and a stale move cycle cannot receive a draft", async () => {
  for (const tracks of [[{...A,size_bytes:777}],[]]) {
    const t=setup();
    const first=t.open({...A,size_bytes:123});
    t.edit();
    t.field.value="unsaved A";
    t.field.input();
    t.reconcile(tracks,{[A.path]:B.path,[B.path]:A.path});
    t.pending[0].resolve(result("ignored"));
    await first;
    await t.save();
    assert.equal(t.saves.length,0);
    assert.equal(t.field.value,"unsaved A");
  }
});

test("reused source path keeps the original queue, lyrics and subsequent tag selection distinct",async()=>{
  const t=setup(), a={...A,file_identity:"file-A",size_bytes:5,modified_epoch:10};
  const moved={...a,path:"sorted/song.mp3",id:"sorted"}, replacement={...a,file_identity:"file-B"};
  const moves={[a.path]:moved.path};
  t.seed([a]); t.bind(a);
  const first=t.open(a);
  t.edit();t.field.value="words A";t.field.input();
  t.reconcile([replacement,moved],moves);
  assert.equal(t.queue()[0].path,moved.path);
  assert.equal(t.pick(),moved.path);
  t.bind(replacement);
  t.reconcile([replacement,moved],moves);
  assert.equal(t.pick(),a.path);
  assert.equal(t.editPath(),a.path);
  t.pending[0].resolve(result("stale"));await first;
  void t.save();
  assert.equal(t.saves[0].expectedIdentity,"file-A");
  assert.equal(t.saves[0].filePath,moved.path);
});
test("draft survives preview, new track and reopening the original",async()=>{
  const t=setup();
  let query=t.open(A); t.pending[0].resolve(result("original")); await query;
  t.edit();t.field.value="unsaved A";t.field.input(); t.edit();
  query=t.open(B);t.pending[1].resolve(result("different")); await query;
  t.edit();assert.equal(t.field.value,"different");
  query=t.open(A); t.pending[2].resolve(result("remote"));await query;
  assert.equal(t.field.value,"unsaved A");
});

test("hardlinks with same file_identity keep independent entries, drafts, tag editor and playlist picker", async () => {
  const t = setup();
  const h1 = { ...A, id: "h1", path: "Dir1/song.mp3", file_identity: "vol:ino:1" };
  const h2 = { ...A, id: "h2", path: "Dir2/song.mp3", file_identity: "vol:ino:1" };
  t.seed([h1, h2]);
  t.bind(h1);

  let load = t.open(h1);
  t.pending[0].resolve(result("orig1"));
  await load;
  t.edit();
  t.field.value = "draft H1";
  t.field.input();

  load = t.open(h2);
  t.pending[1].resolve(result("orig2"));
  await load;
  t.edit();
  assert.equal(t.field.value, "orig2");
  t.field.value = "draft H2";
  t.field.input();

  load = t.open(h1);
  t.pending[2].resolve(result("remote1"));
  await load;
  assert.equal(t.field.value, "draft H1");

  t.reconcile([h1, h2]);
  assert.equal(t.editPath(), h1.path);
  assert.equal(t.pick(), h1.path);

  // Deleting H1 must NEVER substitute H2 in queue, editor, picker, or lyrics save.
  t.reconcile([h2]);
  assert.equal(t.queue().length, 1);
  assert.equal(t.queue()[0].path, h2.path);
  assert.equal(t.editPath(), null);
  assert.equal(t.pick(), null);
  void t.save();
  assert.equal(t.saves.length, 0);
  assert.equal(t.field.value, "draft H1");
});

test("cross-volume move updates queue, editor, picker and draft via verified records and rejects stale maps", async () => {
  const t = setup();
  const a = { ...A, path: "C:/Music/song.mp3", file_identity: "vol1:1" };
  const moved = { ...a, id: "moved-a", path: "D:/Music/song.mp3", file_identity: "vol2:99" };
  const rec = [{ old_path: a.path, new_path: moved.path, old_identity: "vol1:1", new_identity: "vol2:99" }];

  t.seed([a]);
  t.bind(a);
  const openP = t.open(a);
  t.edit();
  t.field.value = "draft crossvol";
  t.field.input();
  t.reconcile([moved], { [a.path]: moved.path }, rec);
  t.pending[0].resolve(result("stale"));
  await openP;

  assert.equal(t.queue().length, 1);
  assert.equal(t.queue()[0].path, moved.path);
  assert.equal(t.queue()[0].file_identity, "vol2:99");
  assert.equal(t.editPath(), moved.path);
  assert.equal(t.pick(), moved.path);
  void t.save();
  assert.equal(t.saves[0].filePath, moved.path);
  assert.equal(t.saves[0].expectedIdentity, "vol2:99");

  // Subsequent refresh with empty move map keeps the updated track.
  t.reconcile([moved], null, null);
  assert.equal(t.queue().length, 1);
  assert.equal(t.queue()[0].file_identity, "vol2:99");

  // Stale record must not redirect replacement R at old path or attach A to unrelated X at new path.
  const t2 = setup();
  const replacement = { ...a, id: "rep", file_identity: "vol1:2" };
  const unrelatedX = { ...moved, id: "ux", file_identity: "vol2:100" };
  t2.seed([replacement]);
  t2.reconcile([replacement, unrelatedX], { [a.path]: moved.path }, rec);
  assert.equal(t2.queue()[0].path, a.path);
  assert.equal(t2.queue()[0].file_identity, "vol1:2");

  const t3 = setup();
  t3.seed([a]);
  t3.reconcile([unrelatedX], { [a.path]: moved.path }, rec);
  assert.equal(t3.queue().length, 0);
});

test("LRCLIB network failure keeps local draft save button visible and working", async () => {
  const t = setup();
  let p = t.open(A);
  t.edit();
  t.field.value = "offline draft";
  t.field.input();
  t.pending[0].reject(new Error("network down"));
  await p;
  assert.equal(t.get("btn-lyrics-save").classList.contains("hidden"), false);
  assert.equal(t.get("btn-lyrics-save").disabled, false);
  void t.save();
  assert.equal(t.saves.length, 1);
  assert.equal(t.saves[0].rawLrc, "offline draft");

  // Reopening a track with existing draft while offline also keeps Save visible and working.
  p = t.open(A);
  assert.equal(t.get("btn-lyrics-save").classList.contains("hidden"), false);
  t.pending[1].reject(new Error("still offline"));
  await p;
  assert.equal(t.get("btn-lyrics-save").classList.contains("hidden"), false);
  assert.equal(t.get("btn-lyrics-save").disabled, false);
});

test("video and music cards expose data-del-id and pass expectedIdentity to delete_library_file", () => {
  assert.match(code, /data-del-lib="\$\{esc\(v\.path\)\}" data-del-id="\$\{esc\(v\.file_identity \|\| ""\)\}"/);
  assert.match(code, /data-del-lib="\$\{esc\(t\.path\)\}" data-del-id="\$\{esc\(t\.file_identity \|\| ""\)\}"/);
  const matches = code.match(/call\("delete_library_file",\s*\{[\s\S]*?expectedIdentity:\s*delLib\.dataset\.delId\s*\|\|\s*null/g) || [];
  assert.equal(matches.length, 2, "all delete_library_file call sites must pass expectedIdentity");
});

test("startup confirmation runs only after successful render and retries transient IPC errors", async () => {
  function setupBoot(invokeImpl, applyImpl) {
    const calls = [];
    const ctx = {
      window: { __TAURI__: { core: { invoke: (cmd, args) => { calls.push(cmd); return invokeImpl(cmd, args, calls); } }, event: {} } },
      document: { getElementById: () => ({ value: "", textContent: "", style: {}, classList: { add(){}, remove(){}, contains:()=>false, toggle(){} } }) },
      console: { error(){} },
      setTimeout,
    };
    const prefix = code.slice(0, code.indexOf('document.addEventListener("DOMContentLoaded"'));
    vm.runInNewContext(
      prefix +
        `\napplyState = (${applyImpl.toString()});\n` +
        `window.boot = { run: (m, d) => bootstrapInitialStateAndConfirm(m, d), confirmed: () => startupConfirmed, rendered: () => firstRenderSucceeded, setFirst: v => { firstRenderSucceeded = v; } };})();`,
      ctx
    );
    return { ...ctx.window.boot, calls };
  }

  // Case 1: Render succeeds -> confirms once.
  const okBoot = setupBoot(
    async (cmd) => cmd === "get_state" ? { version: 1, config: {} } : undefined,
    function () { firstRenderSucceeded = true; return true; }
  );
  assert.equal(await okBoot.run(3, 1), true);
  assert.deepEqual(okBoot.calls, ["get_state", "confirm_update_startup"]);

  // Case 2: Render throws -> NEVER confirms startup!
  const crashBoot = setupBoot(
    async (cmd) => cmd === "get_state" ? { version: 1, config: {} } : undefined,
    function () { throw new Error("render boom"); }
  );
  assert.equal(await crashBoot.run(3, 1), false);
  assert.equal(crashBoot.calls.includes("confirm_update_startup"), false);

  // Case 3: Transient get_state failure (2 fails, 3rd ok) -> retries and confirms.
  let gs = 0;
  const retryGs = setupBoot(
    async (cmd) => {
      if (cmd === "get_state") {
        if (++gs < 3) throw new Error("ipc busy");
        return { version: 1, config: {} };
      }
      return undefined;
    },
    function () { firstRenderSucceeded = true; return true; }
  );
  assert.equal(await retryGs.run(4, 1), true);
  assert.equal(gs, 3);
  assert.equal(retryGs.confirmed(), true);

  // Case 4: Transient confirm_update_startup failure (2 fails, 3rd ok) -> retries and confirms.
  let cf = 0;
  const retryCf = setupBoot(
    async (cmd) => {
      if (cmd === "get_state") return { version: 1, config: {} };
      if (++cf < 3) throw new Error("locked");
      return undefined;
    },
    function () { firstRenderSucceeded = true; return true; }
  );
  assert.equal(await retryCf.run(4, 1), true);
  assert.equal(cf, 3);
  assert.equal(retryCf.confirmed(), true);
});
