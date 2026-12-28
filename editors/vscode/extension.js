// Starts determino's debug adapter. All else is in the adapter, `python -m determino.dap`.
const vscode = require("vscode");
const world = require("./world");

const filters = { "Debugging session": ["determino"] };

/** The adapter writes the file itself: `save` is one of the commands of the debug console. */
async function save() {
  const session = vscode.debug.activeDebugSession;
  const to = session && (await vscode.window.showSaveDialog({ filters, title: "Save this debugging session" }));
  if (to) {
    await session.customRequest("evaluate", { expression: `save "${to.fsPath}"`, context: "repl" });
  }
}

async function open() {
  const [from] = (await vscode.window.showOpenDialog({ filters, title: "Open a debugging session" })) || [];
  if (from) {
    const folder = (vscode.workspace.workspaceFolders || [])[0];
    // Where the source is, and which classes a breakpoint may be in, is as for the first program that can be debugged here.
    const all = vscode.workspace.getConfiguration("launch", folder).get("configurations") || [];
    const { classPath, sourcePaths } = all.find(c => c.type === "determino" && c.classPath) || {};
    const name = from.path.split("/").pop();
    await vscode.debug.startDebugging(folder, { type: "determino", request: "launch", name, session: from.fsPath, classPath, sourcePaths });
  }
}

exports.activate = context => {
  const factory = {
    createDebugAdapterDescriptor(session) {
      const set = vscode.workspace.getConfiguration("determino", session.workspaceFolder).get("python");
      const python = set || (process.platform === "win32" ? "python" : "python3");
      return new vscode.DebugAdapterExecutable(python, ["-m", "determino.dap"]);
    },
  };
  context.subscriptions.push(
    vscode.debug.registerDebugAdapterDescriptorFactory("determino", factory),
    vscode.commands.registerCommand("determino.save", save),
    vscode.commands.registerCommand("determino.open", open),
  );
  world.register(context);
};
