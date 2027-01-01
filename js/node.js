// determino for Node.js: all of determino.js, with `load` for a WebAssembly file on the disk, and what reads a JDK and class files.
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import { initSync, Jdk } from "./determino.js";

export * from "./determino.js";

/**
 * Loads the WebAssembly module. Call it once, before anything else.
 * @returns {Promise<void>}
 */
export async function load() {
  initSync({ module: await readFile(new URL("./pkg/determino_js_bg.wasm", import.meta.url)) });
}

/**
 * The files below a directory by their paths, with `/` on Windows too.
 * @param {string} directory
 * @param {(path: string) => boolean} isWanted
 * @returns {Promise<Record<string, Uint8Array>>}
 */
async function filesOf(directory, isWanted) {
  const all = {};
  for (const f of await readdir(directory, { withFileTypes: true, recursive: true })) {
    const full = path.join(f.parentPath ?? f.path, f.name), at = path.relative(directory, full).split(path.sep).join("/");
    if (f.isFile() && isWanted(at)) all[at] = new Uint8Array(await readFile(full));
  }
  return all;
}

/**
 * The class library of a JDK 17, 21 or 25 on this computer, for `world.java`. Nothing of the JDK runs.
 * @param {string} [home] its directory, by default JAVA_HOME
 * @returns {Promise<Jdk>}
 */
export async function readJdk(home = process.env.JAVA_HOME) {
  if (!home) throw new Error("readJdk needs the directory of a JDK: pass it, or set JAVA_HOME");
  const [release, conf, lib] = await Promise.all([
    readFile(path.join(home, "release")),
    filesOf(path.join(home, "conf"), () => true),
    filesOf(path.join(home, "lib"), (f) => /^(modules|tzdb\.dat|security\/.*)$/.test(f)),
  ]);
  const under = (directory, files) => Object.entries(files).map(([f, bytes]) => [`${directory}/${f}`, bytes]);
  return new Jdk("/jdk", Object.fromEntries([["release", new Uint8Array(release)], ...under("conf", conf), ...under("lib", lib)]));
}

/**
 * The files of a directory of classes, for `files` of `world.java`: `{"shop/Till.class": bytes}`.
 * @param {string} directory
 * @returns {Promise<Record<string, Uint8Array>>}
 */
export const readClasses = (directory) => filesOf(directory, () => true);
