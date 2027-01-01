// The World view: each thread beside the memory as it sees it, with buttons for what can happen next. The adapter says what
// there is (`worldPicture`), and does what a button asks for (`worldCommand`: a command of the debug console).
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const vscode = require("vscode");

/** The requests after which the program runs until the adapter says that it stopped. */
const RUNS = ["continue", "next", "stepIn", "stepOut", "stepBack", "reverseContinue"];

/** A step that no other thread can see says little: an instruction of the thread's own. */
const isOwn = t => t.next.startsWith("own ");

class World {
  constructor(context) {
    this.context = context;
    this.pinned = context.workspaceState.get("determino.pinned", []);
    /** The page of a machine's component, such as DISK. None: the threads beside the memory. */
    this.page = undefined;
    this.machine = 0;
    this.marks = vscode.window.createTextEditorDecorationType({ after: { margin: "0 0 0 2em", color: new vscode.ThemeColor("editorCodeLens.foreground") } });
  }

  /** Called by VS Code when the view is first opened. */
  resolveWebviewView(view) {
    this.view = view;
    const nonce = crypto.randomBytes(16).toString("hex");
    view.webview.options = { enableScripts: true, localResourceRoots: [] };
    view.webview.onDidReceiveMessage(m => this.asked(m).catch(e => vscode.window.showErrorMessage(`determino: ${e.message}`)));
    view.onDidDispose(() => (this.view = undefined));
    view.webview.html = fs.readFileSync(path.join(__dirname, "world.html"), "utf8").replaceAll("NONCE", nonce);
  }

  get session() {
    const session = vscode.debug.activeDebugSession;
    return session && session.type === "determino" ? session : undefined;
  }

  show(picture) {
    this.picture = picture;
    if (this.view) this.view.webview.postMessage(picture || {});
    for (const editor of vscode.window.visibleTextEditors) this.mark(editor);
  }

  /** Shows the world as it is now. Of several of these on their way at once, only the last one shows something. */
  async refresh() {
    const { session } = this, turn = (this.turn = (this.turn || 0) + 1);
    if (!session) return this.show();
    const picture = await session.customRequest("worldPicture", { pinned: this.pinned });
    const { machines } = await session.customRequest("worldMachines");
    const shown = { page: this.page, machine: this.machine < machines.length ? this.machine : 0 };
    const page = await session.customRequest("worldPage", shown);
    if (turn === this.turn && session === this.session) this.show({ ...picture, ...page, ...shown, machines });
  }

  /** Beside each line that a thread stands at: which thread, and what it does next. */
  mark(editor) {
    const lines = new Map();
    for (const t of (this.picture && this.picture.threads) || []) {
      if (t.path && t.line && vscode.Uri.file(t.path).fsPath === editor.document.uri.fsPath && t.line <= editor.document.lineCount) {
        lines.set(t.line, [...(lines.get(t.line) || []), t.state !== "ready" ? `${t.name}: ${t.state}` : isOwn(t) ? t.name : `${t.name}: ${t.next}`]);
      }
    }
    editor.setDecorations(this.marks, [...lines].map(([line, said]) => ({
      range: editor.document.lineAt(line - 1).range,
      renderOptions: { after: { contentText: `◂ ${said.join("  ◂ ")}` } },
    })));
  }

  async asked(m) {
    const session = this.session;
    if (m.kind === "ready") {
      if (session) await this.refresh();
    } else if (m.kind === "open") {
      const editor = await vscode.window.showTextDocument(vscode.Uri.file(m.path), { preserveFocus: true });
      editor.revealRange(editor.document.lineAt(m.line - 1).range, vscode.TextEditorRevealType.InCenterIfOutsideViewport);
    } else if (m.kind === "pin") {
      const name = m.name || (await vscode.window.showInputBox({ title: "Show this field or element for each thread", prompt: "com.acme.Till.opened, this.balance, or till.coins[2]" }));
      if (name) {
        this.pinned = this.pinned.includes(name) ? this.pinned.filter(p => p !== name) : [...this.pinned, name];
        await this.context.workspaceState.update("determino.pinned", this.pinned);
        await this.refresh();
      }
    } else if (m.kind === "page") {
      this.page = m.page;
      this.machine = m.machine;
      if (session) await this.refresh();
    } else if (m.kind === "origin") {
      const { shown } = await session.customRequest("worldOrigin", m.of);
      if (this.view) this.view.webview.postMessage({ origin: shown, line: m.line });
    } else if (m.kind === "ask") {
      const said = await vscode.window.showInputBox({ title: m.title, value: m.value });
      if (said) await this.command(`${m.words} ${said}`, m.thread);
    } else if (m.kind === "command") {
      await this.command(m.words, m.thread);
    }
  }

  async command(words, thread) {
    const said = await this.session.customRequest("worldCommand", { words, thread });
    if (said && said.result) vscode.debug.activeDebugConsole.appendLine(said.result);
    await this.refresh();
  }

  /** Follows what the editor and the adapter say to each other. */
  createDebugAdapterTracker() {
    return {
      onWillReceiveMessage: m => {
        if (RUNS.includes(m.command)) this.show(this.picture && { ...this.picture, runs: true });
      },
      onDidSendMessage: m => {
        if (m.type === "event" && m.event === "stopped") this.refresh().catch(() => {});
      },
      onWillStopSession: () => this.show(),
    };
  }
}

exports.register = context => {
  const world = new World(context);
  context.subscriptions.push(
    world.marks,
    vscode.window.registerWebviewViewProvider("determino.world", world, { webviewOptions: { retainContextWhenHidden: true } }),
    vscode.debug.registerDebugAdapterTrackerFactory("determino", world),
    vscode.window.onDidChangeVisibleTextEditors(editors => editors.forEach(e => world.mark(e))),
    vscode.debug.onDidChangeActiveDebugSession(() => world.refresh().catch(() => {})),
    vscode.commands.registerCommand("determino.world", () => vscode.commands.executeCommand("determino.world.focus")),
  );
};
