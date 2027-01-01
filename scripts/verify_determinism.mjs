// node scripts/verify_determinism.mjs DIRECTORY: what `verify_determinism.py verify` does, in WebAssembly. Needs js/pkg and JAVA_HOME.
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import process from "node:process";
import { Jdk, load, World } from "../js/node.js";

// The same files as determino reads of a JDK on a disk, so that it is known as the same one: see crates/base/src/modules.rs.
const LEFT_OUT = ["src.zip", ".so", ".dylib", ".dll", ".lib", "/jexec", "/jspawnhelper"];
const TOOLS = ["java", "jar", "jarsigner", "javac", "javadoc", "javap", "jdeprscan", "jdeps", "jimage", "jlink", "jmod", "keytool", "serialver"];

async function wholeJdk(home) {
  const all = {};
  for (const f of await readdir(home, { withFileTypes: true, recursive: true })) {
    const full = path.join(f.parentPath ?? f.path, f.name), at = path.relative(home, full).split(path.sep).join("/");
    const isWanted = at === "release" || at.startsWith("conf/") || TOOLS.some((t) => at === `bin/${t}` || at === `bin/${t}.exe`)
      || at.startsWith("lib/") && !at.startsWith("lib/server/") && !at.includes(".dSYM") && !LEFT_OUT.some((e) => at.endsWith(e));
    if (!f.isDirectory() && isWanted) all[at] = new Uint8Array(await readFile(full));
  }
  return new Jdk("/jdk", all);
}

const directory = process.argv[2];
await load();
const jdk = await wholeJdk(process.env.JAVA_HOME);
let wrong = 0;
for (const f of (await readdir(directory)).filter((f) => f.endsWith(".session")).sort()) {
  const again = World.load(await readFile(path.join(directory, f)));
  const end = World.load(await readFile(path.join(directory, f.replace(/session$/, "world"))));
  const isSame = again.stateEquals(end);
  console.log(`${f.replace(/\.session$/, "")}: ${isSame ? "the same" : "DIFFERS"}`);
  wrong += isSame ? 0 : 1;
  again.native.free();
  end.native.free();
}
jdk.free();
process.exit(wrong);
