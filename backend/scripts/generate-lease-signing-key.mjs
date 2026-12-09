#!/usr/bin/env node
import { createPrivateKey, createPublicKey, generateKeyPairSync, sign, verify, createHash } from "node:crypto";
import { mkdir, readFile, stat, writeFile } from "node:fs/promises";
import path from "node:path";

function argument(name, fallback) {
  const index = process.argv.indexOf(name);
  if (index < 0) return fallback;
  const value = process.argv[index + 1];
  if (!value || value.startsWith("--")) throw new Error("Missing value for " + name);
  return value;
}
function sql(value) { return "'" + String(value).replace(/'/g, "''") + "'"; }
function canonicalJwk(key) {
  const publicKey = key.type === "public" ? key : createPublicKey(key);
  const jwk = publicKey.export({ format: "jwk" });
  if (jwk.kty !== "EC" || jwk.crv !== "P-256" || !jwk.x || !jwk.y) {
    throw new Error("Unexpected P-256 public key");
  }
  return { crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y };
}
async function writeExclusive(file, content, mode) {
  await writeFile(file, content, { encoding: "utf8", mode, flag: "wx" });
}
async function main() {
  const rootPath = path.resolve(argument("--root-private", ""));
  const environment = argument("--environment", "");
  const kid = argument("--kid", "");
  const outputDir = path.resolve(argument("--out-dir", "./secure-output/lease-signing"));
  const validDays = Number(argument("--valid-days", "365"));
  if (!rootPath || !["staging", "production"].includes(environment) ||
      !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(kid) ||
      !Number.isSafeInteger(validDays) || validDays < 1 || validDays > 3650) {
    throw new Error("Usage: --root-private <offline-root.pem> --environment staging|production --kid <id> [--out-dir <dir>] [--valid-days 1..3650]");
  }
  const rootInfo = await stat(rootPath);
  if (process.platform !== "win32" && (rootInfo.mode & 0o077) !== 0) {
    throw new Error("Root private key file permissions must be 0600 or stricter");
  }
  const rootPem = await readFile(rootPath, "utf8");
  const rootPrivate = createPrivateKey(rootPem);
  if (rootPrivate.asymmetricKeyType !== "ec" ||
      rootPrivate.asymmetricKeyDetails?.namedCurve !== "prime256v1") {
    throw new Error("Root private key must be P-256");
  }
  await mkdir(outputDir, { recursive: true, mode: 0o700 });
  const outputInfo = await stat(outputDir);
  if (process.platform !== "win32" && (outputInfo.mode & 0o077) !== 0) {
    throw new Error("Output directory permissions must be 0700 or stricter");
  }
  const pair = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const rootPublicJwk = canonicalJwk(rootPrivate);
  const publicJwk = canonicalJwk(pair.publicKey);
  const publicJson = JSON.stringify(publicJwk);
  const now = Math.floor(Date.now() / 1000);
  const validUntil = now + validDays * 86400;
  const registryPayload = JSON.stringify([
    "TikTokReader signing key registry v1",
    environment,
    kid,
    "ES256",
    publicJson,
    now,
    validUntil,
  ]);
  const rootSignature = sign("sha256", Buffer.from(registryPayload, "utf8"), {
    key: rootPrivate,
    dsaEncoding: "ieee-p1363",
  }).toString("base64url");
  if (!verify("sha256", Buffer.from(registryPayload, "utf8"), {
    key: createPublicKey(rootPrivate),
    dsaEncoding: "ieee-p1363",
  }, Buffer.from(rootSignature, "base64url"))) {
    throw new Error("Generated root signature did not verify");
  }

  const privatePem = pair.privateKey.export({ type: "pkcs8", format: "pem" }).toString();
  const sqlText =
    "INSERT INTO signing_key_registry " +
    "(kid,environment,algorithm,public_jwk,status,valid_from,valid_until,revoked_at,root_signature,created_at) VALUES (" +
    [sql(kid), sql(environment), sql("ES256"), sql(publicJson), sql("ACTIVE"),
      String(now), String(validUntil), "NULL", sql(rootSignature), String(now)].join(",") +
    ");\n";
  const publicFingerprint = createHash("sha256").update(publicJson).digest("base64url");
  await writeExclusive(path.join(outputDir, "lease-signing-private.pkcs8.pem"), privatePem, 0o600);
  await writeExclusive(path.join(outputDir, "lease-signing-public.jwk.json"), publicJson + "\n", 0o644);
  await writeExclusive(path.join(outputDir, "lease-signing-registry.sql"), sqlText, 0o644);
  await writeExclusive(path.join(outputDir, "lease-signing-config.txt"),
    "LEASE_SIGNING_KEY_ID=" + kid + "\n" +
    "LEASE_ROOT_PUBLIC_KEY_JWK=" + JSON.stringify(rootPublicJwk) + "\n" +
    "LEASE_ENVIRONMENT=" + environment + "\n", 0o644);

  process.stdout.write("Operational P-256 ES256 key generated for " + environment + ".\n");
  process.stdout.write("kid: " + kid + "\n");
  process.stdout.write("valid_from: " + now + "\n");
  process.stdout.write("valid_until: " + validUntil + "\n");
  process.stdout.write("Public-key fingerprint (SHA-256 Base64URL): " + publicFingerprint + "\n");
  process.stdout.write("Private key file (load only into the matching Worker Secret): " +
    path.join(outputDir, "lease-signing-private.pkcs8.pem") + "\n");
  process.stdout.write("Public registry SQL (contains no private key): " +
    path.join(outputDir, "lease-signing-registry.sql") + "\n");
  process.stdout.write("Do not commit the output directory. Keep the root private key offline.\n");
}
main().catch(error => {
  process.stderr.write("Signing key generation failed: " + (error instanceof Error ? error.message : "unknown error") + "\n");
  process.exitCode = 1;
});
