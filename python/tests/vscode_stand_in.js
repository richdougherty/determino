// The VS Code extension with a stand-in for the editor: it starts the adapter that the extension names, as VS Code does, has it stop in
// a method, and uses the World view and the commands. `node vscode_stand_in.js FOLDER PYTHON LAUNCH SESSION`, where FOLDER has the
// extension, LAUNCH is the configuration as JSON, and SESSION is a file to save to.
const assert = require("node:assert");
const { spawn } = require("node:child_process");
const { EventEmitter } = require("node:events");
const Module = require("node:module");
const path = require("node:path");

const [folder, python, launch, saved] = process.argv.slice(2);
const events = new EventEmitter();
const commands = {}, posted = [], errors = [], started = [], appended = [];
let descriptors, trackers, views, session, answers = {}, kept = {};

const vscode = {
  ThemeColor: class {},
  Uri: { file: p => ({ fsPath: path.normalize(p), path: p.replaceAll("\\", "/") }) },
  DebugAdapterExecutable: class {
    constructor(command, args) {
      Object.assign(this, { command, args });
    }
  },
  TextEditorRevealType: { InCenterIfOutsideViewport: 2 },
  window: {
    visibleTextEditors: [],
    createTextEditorDecorationType: () => ({ dispose() {} }),
    registerWebviewViewProvider: (id, provider) => (views = { id, provider }),
    onDidChangeVisibleTextEditors: f => events.on("editors", f),
    showErrorMessage: m => errors.push(m),
    showSaveDialog: async () => vscode.Uri.file(saved),
    showOpenDialog: async () => [vscode.Uri.file(saved)],
    showInputBox: async o => answers[o.title],
    showTextDocument: async uri => editor(uri.fsPath),
  },
  workspace: {
    workspaceFolders: [{ name: "shop" }],
    getConfiguration: section => ({ get: key => ({ "determino.python": python, "launch.configurations": [{ type: "java" }, JSON.parse(launch)] })[`${section}.${key}`] }),
  },
  commands: { registerCommand: (name, f) => (commands[name] = f), executeCommand: async name => commands[name]() },
  debug: {
    registerDebugAdapterDescriptorFactory: (type, f) => (descriptors = { type, f }),
    registerDebugAdapterTrackerFactory: (type, f) => (trackers = { type, f }),
    onDidChangeActiveDebugSession: f => events.on("session", f),
    activeDebugConsole: { appendLine: l => appended.push(l) },
    startDebugging: async (at, configuration) => started.push(configuration),
    get activeDebugSession() {
      return session;
    },
  },
};
const load = Module._load;
Module._load = (name, ...rest) => (name === "vscode" ? vscode : load(name, ...rest));

function editor(file) {
  const uri = vscode.Uri.file(file);
  const e = { marks: [], shown: [], document: { uri, lineCount: 40, lineAt: n => ({ range: n + 1 }) } };
  e.setDecorations = (_, all) => (e.marks = all.map(m => `${m.range} ${m.renderOptions.after.contentText}`));
  e.revealRange = r => e.shown.push(r);
  vscode.window.visibleTextEditors.push(e);
  return e;
}

/** A debugging session with the adapter, whose messages the extension's tracker sees. */
class Session {
  constructor() {
    this.type = "determino";
    const { command, args } = descriptors.f.createDebugAdapterDescriptor(this);
    this.adapter = spawn(command, args, { stdio: ["pipe", "pipe", "inherit"] });
    this.tracker = trackers.f.createDebugAdapterTracker(this);
    this.seq = 0;
    this.waiting = new Map();
    this.told = new EventEmitter();
    let left = Buffer.alloc(0);
    this.adapter.stdout.on("data", data => {
      left = Buffer.concat([left, data]);
      for (;;) {
        const end = left.indexOf("\r\n\r\n");
        const length = end < 0 ? 0 : Number(/Content-Length: (\d+)/.exec(left.subarray(0, end))[1]);
        if (end < 0 || left.length < end + 4 + length) return;
        this.hears(JSON.parse(left.subarray(end + 4, end + 4 + length)));
        left = left.subarray(end + 4 + length);
      }
    });
  }

  hears(m) {
    this.tracker.onDidSendMessage(m);
    if (m.type === "event") return this.told.emit(m.event, m.body);
    const [done, failed] = this.waiting.get(m.request_seq);
    m.success ? done(m.body) : failed(new Error(m.message));
  }

  customRequest(command, args) {
    const m = { seq: ++this.seq, type: "request", command, arguments: args };
    this.tracker.onWillReceiveMessage(m);
    const body = Buffer.from(JSON.stringify(m));
    this.adapter.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
    this.adapter.stdin.write(body);
    this.told.emit(command);
    return new Promise((done, failed) => this.waiting.set(m.seq, [done, failed]));
  }

  until(event) {
    return new Promise(done => this.told.once(event, done));
  }
}

/** The next picture that the view is sent for which `is` holds. */
async function picture(is) {
  for (;;) {
    const at = posted.findIndex(is);
    if (at >= 0) return posted.splice(0, at + 1).pop();
    assert.deepEqual(errors, []);
    await new Promise(done => events.once("posted", done));
  }
}

async function main() {
  const extension = require(folder);
  const context = { subscriptions: [], workspaceState: { get: (k, other) => kept[k] ?? other, update: async (k, v) => void (kept[k] = v) } };
  extension.activate(context);
  const manifest = require(path.join(folder, "package.json"));
  for (const c of manifest.contributes.commands) assert.ok(commands[c.command], `${c.command} has a title and no code`);
  assert.equal(descriptors.type, manifest.contributes.debuggers[0].type);
  assert.ok(Object.values(manifest.contributes.views).flat().some(v => v.id === views.id));

  // The view is open before a session begins: it has nothing to show, and says so without a fault.
  let button;
  const webview = { postMessage: m => (posted.push(m), events.emit("posted")), onDidReceiveMessage: f => (button = f) };
  views.provider.resolveWebviewView({ webview, onDidDispose() {} });
  assert.match(webview.html, /<script nonce="[0-9a-f]{32}">/);
  assert.ok(!webview.html.includes("NONCE"));
  await button({ kind: "ready" });
  assert.deepEqual(posted, []);

  session = new Session();
  events.emit("session", session);
  const configuration = JSON.parse(launch);
  const file = path.join(configuration.sourcePaths[0], "shop", "Kitchen.java");
  const source = editor(file);
  const ready = session.until("initialized");
  await session.customRequest("initialize", { adapterID: "determino" });
  await ready;
  await session.customRequest("launch", configuration);
  await session.customRequest("setFunctionBreakpoints", { breakpoints: [{ name: "shop.Kitchen.cook" }] });
  const stopped = session.until("stopped");
  await session.customRequest("configurationDone");
  await stopped;

  // It stops: the view has the threads, and the source has them beside their lines.
  const first = await picture(p => p.threads?.some(t => t.name === "cook" && t.line === 14));
  const cook = first.threads.find(t => t.name === "cook").step;
  assert.ok(source.marks.some(m => m.startsWith("14 ◂ cook")), source.marks);

  // Its buttons.
  await button({ kind: "pin", name: "shop.Kitchen.none" });
  assert.ok((await picture(p => p.places?.some(q => q.name === "shop.Kitchen.none"))).places);
  assert.deepEqual(kept["determino.pinned"], ["shop.Kitchen.none"]);
  await button({ kind: "pin", name: "shop.Kitchen.none" });
  assert.ok(!(await picture(p => p.places)).places.some(q => q.name === "shop.Kitchen.none"));
  await button({ kind: "command", words: `hold ${cook}` });
  assert.equal((await picture(p => p.threads)).threads.find(t => t.name === "cook").state, "held");
  await button({ kind: "command", words: `resume ${cook}` });
  assert.notEqual((await picture(p => p.threads)).threads.find(t => t.name === "cook").state, "held");
  answers = { "Seconds that pass": "1" };
  await button({ kind: "ask", words: "tick", title: "Seconds that pass", value: "1" });
  await picture(p => p.threads);
  await button({ kind: "open", path: file, line: 14 });
  assert.deepEqual(vscode.window.visibleTextEditors.at(-1).shown, [14]);
  assert.deepEqual(errors, []);
  await button({ kind: "command", words: "nothing" });
  assert.match(errors.pop(), /^determino: .*unknown command/);

  // A page of one component, whose changed lines are marked, and back.
  await button({ kind: "page", page: "HEAP", machine: 0 });
  const heap = await picture(p => p.page === "HEAP");
  assert.deepEqual(heap.sections.map(s => s.title), ["HEAP", "COLLECTABLE"]);
  assert.ok(heap.sections[0].lines.some(l => /java\.lang\.String$/.test(l.text)), JSON.stringify(heap.sections[0].lines.slice(0, 9)));
  assert.ok(heap.pages.includes("DISK") && heap.machines.length === 1);
  await button({ kind: "command", words: "tick 1" });
  await button({ kind: "page", page: "CLOCK", machine: 0 });
  assert.ok((await picture(p => p.page === "CLOCK")).sections[0].lines.some(l => l.changed));
  await button({ kind: "page", page: "TIMELINE", machine: 0 });
  assert.ok((await picture(p => p.page === "TIMELINE")).sections[0].lines.some(l => /main/.test(l.text)));
  // What the last command changed, with who stored it, and the faults, each a button.
  await button({ kind: "page", page: "CHANGES", machine: 0 });
  await picture(p => p.page === "CHANGES");
  await button({ kind: "command", words: "set this.plates = 7" });
  const changes = await picture(p => p.page === "CHANGES" && p.sections.some(s => s.lines.some(l => l.origin)));
  await button({ kind: "origin", of: changes.sections.flatMap(s => s.lines).find(l => l.origin).origin, line: 0 });
  assert.match((await picture(p => p.origin)).origin, /^(stored by|not ) ?/);
  await button({ kind: "page", page: "FAULTS", machine: 0 });
  const faults = (await picture(p => p.page === "FAULTS")).sections;
  // Windows has no signals.
  const fault = faults.flatMap(s => s.lines).find(l => /^signal /.test(l.text)) || faults.flatMap(s => s.lines).find(l => l.words);
  assert.match(fault.words, /^faults /);
  await button({ kind: "command", words: fault.words });
  await picture(p => p.page === "FAULTS");
  await button({ kind: "command", words: "back" });
  // The user goes to another page while the contents of one are on their way: no page shows another's.
  posted.length = 0;
  let other;
  session.told.once("worldPage", () => (other = button({ kind: "page", page: "DISK", machine: 0 })));
  await button({ kind: "page", page: "HEAP", machine: 0 });
  await other;
  for (const p of posted.filter(p => p.page)) assert.equal(p.sections[0].title, { HEAP: "HEAP", DISK: "UNSYNCED WRITES" }[p.page]);
  assert.equal(posted.at(-1).page, "DISK");
  posted.length = 0;
  await button({ kind: "page", machine: 0 });
  assert.equal((await picture(p => p.threads)).sections, undefined);

  // The session is saved, and opened with the paths of the program's own configuration.
  await commands["determino.save"]();
  await commands["determino.open"]();
  const { classPath, sourcePaths } = configuration;
  assert.deepEqual(started, [{ type: "determino", request: "launch", name: path.basename(saved), session: vscode.Uri.file(saved).fsPath, classPath, sourcePaths }]);

  // While the program runs the view says so, and at the end of the session it is empty.
  session.customRequest("continue", { threadId: 1 });
  assert.ok(posted.at(-1).runs);
  session.tracker.onWillStopSession();
  assert.deepEqual(posted.at(-1), {});
  assert.deepEqual(source.marks, []);
  session.adapter.kill();
  console.log("done");
}

main().then(() => process.exit(0), e => {
  console.error(e);
  process.exit(1);
});
