// The packed archive as somebody's project has it: `node --test js/test/package.test.mjs`, after js/pack.sh. JAVA_HOME is a JDK.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test, { after } from "node:test";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url)), made = path.join(here, "../target");
const archive = fs.readdirSync(made).filter((f) => f.endsWith(".tar.gz")).sort().pop();
const project = fs.mkdtempSync(path.join(os.tmpdir(), "determino-npm-"));
after(() => fs.rmSync(project, { recursive: true }));
const does = (program, ...words) =>
  execFileSync(program, words, { cwd: project, encoding: "utf8", shell: process.platform === "win32", stdio: ["ignore", "pipe", "pipe"] });

fs.writeFileSync(path.join(project, "package.json"), '{"type": "module"}');
does("npm", "install", "--offline", "--no-audit", "--no-fund", path.join(made, archive));
does(path.join(process.env.JAVA_HOME, "bin/javac"), "-g", "-d", "classes", path.join(here, "Till.java"));

const SCRIPT = `
import { load, readClasses, readJdk, World } from "determino";

await load();
const world = new World();
const machine = world.java(await readJdk(), { main: "Till", files: await readClasses("classes"), memory: "arm" });
const [ann, bob] = machine.beginAll(["Ann", "Bob"]);
ann.until("Till.pay:6");
bob.until("Till.pay:6");
world.run();
console.log(machine.console);
`;

test("a program for Node.js reads a JDK and classes from the disk", () => {
  fs.writeFileSync(path.join(project, "till.js"), SCRIPT);
  assert.equal(does("node", "till.js").trim(), "left: -60");
});

test("the types are those of the code", () => {
  // As `tsc --init` has it: wasm-bindgen's own types need the DOM and `Symbol.dispose`.
  const strict = { strict: true, skipLibCheck: true, noEmit: true, target: "es2022", types: [] };
  const checked = (name, text, options) => {
    fs.writeFileSync(path.join(project, name), text);
    fs.writeFileSync(path.join(project, "tsconfig.json"), JSON.stringify({ compilerOptions: { ...strict, ...options }, files: [name] }));
    try {
      return does(process.env.TSC ?? "tsc", "-p", ".");
    } catch (e) {
      return e.stdout;
    }
  };
  assert.equal(checked("till.ts", SCRIPT.replace("console.log(machine.console)", "const at: boolean = ann.isGone"), { module: "nodenext", lib: ["es2023"] }), "");
  assert.match(checked("wrong.ts", SCRIPT.replace('until("Till.pay:6")', "until(6)"), { module: "nodenext", lib: ["es2023", "dom"] }), /TS2345: Argument of type 'number'/);
  // In a browser there is no disk to read a JDK from.
  assert.match(checked("page.ts", SCRIPT, { module: "esnext", moduleResolution: "bundler", lib: ["es2023", "dom"] }), /has no exported member '?(readClasses|readJdk)/);
});
