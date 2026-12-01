// CRA에 필요한 공개 변수만 최상위 .env에서 전달합니다. 외부 환경변수가 우선합니다.
const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const dotenv = require("dotenv");

function frontendEnv(base = process.env, envPath = path.resolve(__dirname, "../../.env")) {
  const result = { ...base };
  if (!fs.existsSync(envPath)) return result; // CI와 Docker는 명시적으로 주입한 값을 사용합니다.
  const parsed = dotenv.parse(fs.readFileSync(envPath));
  for (const [key, value] of Object.entries(parsed)) {
    if (key.startsWith("REACT_APP_") && result[key] === undefined) result[key] = value;
  }
  return result;
}

module.exports = { frontendEnv };
if (require.main === module) {
  const action = process.argv[2];
  if (!["start", "build"].includes(action)) throw new Error("start 또는 build 작업이 필요합니다.");
  const script = require.resolve(`react-scripts/scripts/${action}.js`);
  const child = spawnSync(process.execPath, [script, ...process.argv.slice(3)], {
    cwd: path.resolve(__dirname, ".."), env: frontendEnv(), stdio: "inherit",
  });
  if (child.error) throw child.error;
  process.exit(child.status ?? 1);
}
