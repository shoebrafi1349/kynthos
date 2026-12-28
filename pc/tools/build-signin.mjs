// Builds the Windows sign-in part of Wake and unlock (pc/signin) and puts it where the app build picks it up
// (src-tauri/resources/signin). It only builds: it never starts the setup program.
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), "..");
const signin = path.join(root, "signin");
const target = path.join(signin, "target");
const out = path.join(root, "src-tauri", "resources", "signin");
const files = ["kynthos-signin-setup.exe"];

function stop(text) {
  console.error(`build:signin: ${text}`);
  process.exit(1);
}

// The temperature helper is built by hand (fan-helper/build.ps1) and not in git: never ship an app without it.
const fanHelper = path.join(root, "src-tauri", "resources", "fan-helper", "KynthosFanHelper.exe");
if (!existsSync(fanHelper)) stop(`${fanHelper} is missing. Run fan-helper/build.ps1 first.`);

if (!existsSync(path.join(signin, "Cargo.toml"))) stop(`${signin} is missing, so Wake and unlock cannot be built.`);

// From its own folder, so signin/.cargo/config.toml (static C runtime) counts, and into its own target folder.
// The DLL and the power-on service come first: the setup program carries them inside.
for (const part of ["kynthos_signin", "kynthos-wake", "kynthos-signin-setup"]) {
  const built = spawnSync("cargo", ["build", "--release", "--locked", "-p", part], {
    cwd: signin,
    env: { ...process.env, CARGO_TARGET_DIR: target },
    stdio: "inherit",
  });
  if (built.error) stop(`cargo did not start (${built.error.message}).`);
  if (built.status !== 0) stop(`building ${part} failed, see above.`);
}

mkdirSync(out, { recursive: true });
for (const name of files) {
  const from = path.join(target, "release", name);
  const to = path.join(out, name);
  if (!existsSync(from)) stop(`${from} was not built.`);
  // An unchanged file keeps its date, so the app is not compiled again for nothing.
  if (!existsSync(to) || !readFileSync(from).equals(readFileSync(to))) copyFileSync(from, to);
  console.log(`build:signin: ${name} is ready`);
}
