#!/usr/bin/env node
import { createHash, generateKeyPairSync, createPublicKey } from "node:crypto";
import { mkdir, stat, writeFile } from "node:fs/promises";
import path from "node:path";

function argument(name, fallback) {
  const index = process.argv.indexOf(name);
  if (index < 0) return fallback;
  const value = process.argv[index + 1];
  if (!value || value.startsWith("--")) throw new Error("Missing value for " + name);
  return value;
}
function canonicalJwk(key) {
  const jwk = createPublicKey(key).export({ format: "jwk" });
  if (jwk.kty !== "EC" || jwk.crv !== "P-256" || !jwk.x || !jwk.y) {
    throw new Error("Unexpected root key type");
  }
  return { crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y };
}
async function writeExclusive(file, content, mode) {
  await writeFile(file, content, { encoding: "utf8", mode, flag: "wx" });
}
async function main() {
  const outputDir = path.resolve(argument("--out-dir", "./secure-output/lease-root"));
  await mkdir(outputDir, { recursive: true, mode: 0o700 });
  const outputInfo = await stat(outputDir);
  if (process.platform !== "win32" && (outputInfo.mode & 0o077) !== 0) {
    throw new Error("Output directory permissions must be 0700 or stricter");
  }
  const { privateKey, publicKey } = generateKeyPairSync("ec", {
    namedCurve: "prime256v1",
    privateKeyEncoding: { type: "pkcs8", format: "pem" },
    publicKeyEncoding: { type: "spki", format: "pem" },
  });
  const jwk = canonicalJwk(publicKey);
  const jwkJson = JSON.stringify(jwk);
  const fingerprint = createHash("sha256").update(jwkJson).digest("base64url");
  await writeExclusive(path.join(outputDir, "lease-root-private.pkcs8.pem"), privateKey, 0o600);
  await writeExclusive(path.join(outputDir, "lease-root-public.jwk.json"), jwkJson + "\n", 0o644);
  await writeExclusive(path.join(outputDir, "lease-root-fingerprint.txt"), fingerprint + "\n", 0o644);
  process.stdout.write("Root P-256 key pair generated.\n");
  process.stdout.write("Private key saved with owner-only permissions: " +
    path.join(outputDir, "lease-root-private.pkcs8.pem") + "\n");
  process.stdout.write("Public trust anchor: " + path.join(outputDir, "lease-root-public.jwk.json") + "\n");
  process.stdout.write("Public fingerprint (SHA-256 Base64URL): " + fingerprint + "\n");
  process.stdout.write("Keep the root private key offline. Never commit or upload it.\n");
}
main().catch(error => {
  process.stderr.write("Key generation failed: " + (error instanceof Error ? error.message : "unknown error") + "\n");
  process.exitCode = 1;
});
