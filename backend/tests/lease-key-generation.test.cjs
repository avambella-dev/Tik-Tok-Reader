const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto, createPrivateKey, createPublicKey, sign, verify } = require("node:crypto");
globalThis.crypto = webcrypto;

const ROOT_SCRIPT = path.join(__dirname, "..", "scripts", "generate-lease-root.mjs");
const SIGNING_SCRIPT = path.join(__dirname, "..", "scripts", "generate-lease-signing-key.mjs");
const MIGRATIONS = path.join(__dirname, "..", "migrations");

function run(script, args) {
  return spawnSync(process.execPath, [script, ...args], { encoding: "utf8" });
}
function applyMigrations(db) {
  for (const file of fs.readdirSync(MIGRATIONS).filter(x => /^\d+_.*\.sql$/.test(x)).sort()) {
    db.exec(fs.readFileSync(path.join(MIGRATIONS, file), "utf8"));
  }
}
test("offline key tools generate owner-only P-256 private keys and a root-verifiable registry SQL row", t => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "ttr-lease-root-"));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const rootDir = path.join(root, "root");
  const rootRun = run(ROOT_SCRIPT, ["--out-dir", rootDir]);
  assert.equal(rootRun.status, 0, rootRun.stderr);
  assert.equal(rootRun.stdout.includes("PRIVATE KEY-----"), false);
  const rootPrivatePath = path.join(rootDir, "lease-root-private.pkcs8.pem");
  const rootPublicPath = path.join(rootDir, "lease-root-public.jwk.json");
  assert.equal(fs.statSync(rootPrivatePath).mode & 0o777, 0o600);
  const rootPrivatePem = fs.readFileSync(rootPrivatePath, "utf8");
  const rootPublicJwk = JSON.parse(fs.readFileSync(rootPublicPath, "utf8"));

  const signingDir = path.join(root, "staging");
  const signingRun = run(SIGNING_SCRIPT, [
    "--root-private", rootPrivatePath,
    "--environment", "staging",
    "--kid", "staging-lease-test-01",
    "--valid-days", "30",
    "--out-dir", signingDir,
  ]);
  assert.equal(signingRun.status, 0, signingRun.stderr);
  assert.equal(signingRun.stdout.includes("PRIVATE KEY-----"), false);
  const privatePath = path.join(signingDir, "lease-signing-private.pkcs8.pem");
  const publicPath = path.join(signingDir, "lease-signing-public.jwk.json");
  const sqlPath = path.join(signingDir, "lease-signing-registry.sql");
  assert.equal(fs.statSync(privatePath).mode & 0o777, 0o600);
  const publicJwk = JSON.parse(fs.readFileSync(publicPath, "utf8"));
  const config = fs.readFileSync(path.join(signingDir, "lease-signing-config.txt"), "utf8");
  assert.match(config, /LEASE_SIGNING_KEY_ID=staging-lease-test-01/);
  assert.ok(config.includes("LEASE_ROOT_PUBLIC_KEY_JWK=" + JSON.stringify(rootPublicJwk)));

  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec("PRAGMA foreign_keys=ON");
  applyMigrations(db);
  db.exec(fs.readFileSync(sqlPath, "utf8"));
  const row = db.prepare("SELECT * FROM signing_key_registry WHERE kid=?").get("staging-lease-test-01");
  assert.equal(row.environment, "staging");
  assert.equal(row.algorithm, "ES256");
  assert.equal(row.status, "ACTIVE");
  assert.deepEqual(JSON.parse(row.public_jwk), publicJwk);

  const canonicalPublic = JSON.stringify({ crv: "P-256", kty: "EC", x: publicJwk.x, y: publicJwk.y });
  const registryPayload = JSON.stringify([
    "TikTokReader signing key registry v1",
    row.environment, row.kid, row.algorithm, canonicalPublic, row.valid_from, row.valid_until,
  ]);
  const rootKey = createPublicKey({
    key: rootPublicJwk,
    format: "jwk",
  });
  assert.equal(verify("sha256", Buffer.from(registryPayload), {
    key: rootKey, dsaEncoding: "ieee-p1363",
  }, Buffer.from(row.root_signature, "base64url")), true);

  const operationalPrivate = createPrivateKey(fs.readFileSync(privatePath, "utf8"));
  const derivedPublic = createPublicKey(operationalPrivate).export({ format: "jwk" });
  assert.equal(derivedPublic.x, publicJwk.x);
  assert.equal(derivedPublic.y, publicJwk.y);
  const probe = Buffer.from("TikTokReader offline keypair check");
  const probeSignature = sign("sha256", probe, { key: operationalPrivate, dsaEncoding: "ieee-p1363" });
  assert.equal(verify("sha256", probe, {
    key: createPublicKey({ key: publicJwk, format: "jwk" }),
    dsaEncoding: "ieee-p1363",
  }, probeSignature), true);
});

test("operational key generator rejects a root private key with broad POSIX permissions", t => {
  if (process.platform === "win32") return t.skip("POSIX permission bits are not enforced on Windows");
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "ttr-lease-perms-"));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const rootDir = path.join(root, "root");
  const rootRun = run(ROOT_SCRIPT, ["--out-dir", rootDir]);
  assert.equal(rootRun.status, 0, rootRun.stderr);
  const rootPrivatePath = path.join(rootDir, "lease-root-private.pkcs8.pem");
  fs.chmodSync(rootPrivatePath, 0o644);
  const result = run(SIGNING_SCRIPT, [
    "--root-private", rootPrivatePath,
    "--environment", "staging",
    "--kid", "staging-lease-test-02",
    "--out-dir", path.join(root, "signing"),
  ]);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /permissions must be 0600 or stricter/);
});
