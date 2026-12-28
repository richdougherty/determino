// Starts determino's debug adapter. All else is in the adapter, `python -m determino.dap`.
const vscode = require("vscode");

exports.activate = context => {
  const factory = {
    createDebugAdapterDescriptor(session) {
      const set = vscode.workspace.getConfiguration("determino", session.workspaceFolder).get("python");
      const python = set || (process.platform === "win32" ? "python" : "python3");
      return new vscode.DebugAdapterExecutable(python, ["-m", "determino.dap"]);
    },
  };
  context.subscriptions.push(vscode.debug.registerDebugAdapterDescriptorFactory("determino", factory));
};
