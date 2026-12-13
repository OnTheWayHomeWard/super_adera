// Runs vitest. Node 25+ ships its own (experimental) Web Storage on globalThis, which hides jsdom's sessionStorage in the
// tests; there it is switched off. Node 22 (CI, the Docker build) does not need the flag, so nothing is added there.
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const major = Number(process.versions.node.split(".")[0]);
const env = { ...process.env };
if (major >= 25 && !(env.NODE_OPTIONS ?? "").includes("webstorage")) {
  env.NODE_OPTIONS = `${env.NODE_OPTIONS ?? ""} --no-experimental-webstorage`.trim();
}
const bin = fileURLToPath(new URL("../node_modules/vitest/vitest.mjs", import.meta.url));
const child = spawn(process.execPath, [bin, ...process.argv.slice(2)], { stdio: "inherit", env });
child.on("exit", (code, signal) => process.exit(signal ? 1 : (code ?? 1)));
