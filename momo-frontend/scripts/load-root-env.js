// Load the single repository-root .env before invoking Create React App.
// CRA only auto-loads .env files from the frontend package directory.
"use strict";

const path = require("path");
const { spawn } = require("child_process");
const dotenv = require("dotenv");

const [command, ...rawArgs] = process.argv.slice(2);
const scriptByCommand = {
  start: "start.js",
  build: "build.js",
  test: "test.js",
};

if (!scriptByCommand[command]) {
  console.error("Usage: node scripts/load-root-env.js <start|build|test> [CRA arguments] [--shared|--local]");
  process.exit(2);
}

const repositoryRoot = path.resolve(__dirname, "..", "..");
const frontendRoot = path.resolve(__dirname, "..");
const rootEnvPath = path.join(repositoryRoot, ".env");

const loaded = dotenv.config({ path: rootEnvPath });
// CI builds may intentionally provide environment variables without a local .env.
if (loaded.error && loaded.error.code !== "ENOENT") {
  console.error("Failed to load repository-root .env:", loaded.error.message);
  process.exit(1);
}

const args = [...rawArgs];
const sharedIndex = args.indexOf("--shared");
const localIndex = args.indexOf("--local");

if (sharedIndex !== -1 && localIndex !== -1) {
  console.error("Use either --shared or --local, not both.");
  process.exit(2);
}
if (sharedIndex !== -1) {
  args.splice(sharedIndex, 1);
  process.env.REACT_APP_API_BASE_URL = "http://192.168.0.166:8111";
}
if (localIndex !== -1) {
  args.splice(localIndex, 1);
  process.env.REACT_APP_API_BASE_URL = "http://localhost:8111";
}

const reactScriptsEntry = path.join(
  frontendRoot,
  "node_modules",
  "react-scripts",
  "scripts",
  scriptByCommand[command]
);

const child = spawn(process.execPath, [reactScriptsEntry, ...args], {
  cwd: frontendRoot,
  env: process.env,
  stdio: "inherit",
});

child.on("error", (error) => {
  console.error("Failed to start react-scripts:", error.message);
  process.exitCode = 1;
});

child.on("exit", (code, signal) => {
  process.exitCode = code ?? (signal ? 1 : 0);
});
