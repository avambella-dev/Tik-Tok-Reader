/**
 * Discord DM adapter backed by a durable, long-lived delivery ledger.
 *
 * The ledger deliberately prevents automatic resends after an ambiguous send
 * outcome. Discord nonce enforcement only covers a short recent window and
 * is not a permanent idempotency guarantee.
 */
import {
  SecurityNotificationDeliveryError,
  type SecurityNotificationProvider,
  type SecurityOutboxDatabase,
  type SecurityOutboxEvent,
} from "./security-event-outbox";
import { resolveDiscordDmRecipient } from "./discord-notification-recipient";

export interface DiscordDmProviderConfig {
  enabled?: string;
  botToken?: string;
  fetcher?: typeof fetch;
  timeoutMs?: number;
  nowSeconds?: () => number;
}

interface DiscordChannelResponse { id?: unknown; }
interface DiscordMessageResponse { id?: unknown; }
interface DiscordRateLimitBody { retry_after?: unknown; }
interface DeliveryLedgerRow {
  status: "PREPARED" | "SENDING" | "SENT" | "UNKNOWN" | "SUPPRESSED" | "FAILED";
  nonce: string;
  channel_id: string | null;
  message_id: string | null;
  error_code: string | null;
  updated_at: number;
  send_started_at: number | null;
}

const API_BASE = "https://discord.com/api/v10";
const MAX_RESPONSE_BYTES = 16_384;
const STALE_SEND_SECONDS = 120;
const ALLOWED_EVENTS: Record<string, string> = {
  ACCOUNT_RECOVERY_STARTED:
    "Tik Tok Reader: Se inició una solicitud de recuperación de cuenta. Si no reconoces esta actividad, revisa la bandeja de seguridad de la aplicación.",
  ACCOUNT_RECOVERY_CANCELLED:
    "Tik Tok Reader: Se canceló una solicitud de recuperación de cuenta. Si no reconoces esta actividad, revisa la seguridad de tu cuenta.",
  ACCOUNT_RECOVERY_APPROVED:
    "Tik Tok Reader: Una solicitud de recuperación de cuenta fue aprobada. Revisa la aplicación para conocer los siguientes pasos.",
};

function isSnowflake(value: unknown): value is string {
  return typeof value === "string" && /^\d{17,20}$/.test(value);
}

async function readLimitedJson<T>(response: Response): Promise<T | null> {
  const declared = Number(response.headers.get("content-length") ?? "0");
  if (Number.isFinite(declared) && declared > MAX_RESPONSE_BYTES) {
    throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
  }
  if (!response.body) return null;
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > MAX_RESPONSE_BYTES) {
        await reader.cancel();
        throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
      }
      chunks.push(part.value);
    }
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  try {
    return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes)) as T;
  } catch {
    throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
  }
}

async function stableNonce(idempotencyKey: string): Promise<string> {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(idempotencyKey),
  );
  return Array.from(new Uint8Array(digest))
    .map(value => value.toString(16).padStart(2, "0"))
    .join("")
    .slice(0, 25);
}

function retryAfterSeconds(response: Response, body: DiscordRateLimitBody | null): number {
  const header = Number(response.headers.get("retry-after"));
  const bodyValue = typeof body?.retry_after === "number" ? body.retry_after : Number.NaN;
  const seconds = Number.isFinite(bodyValue) ? bodyValue : header;
  return Number.isFinite(seconds) && seconds > 0
    ? Math.min(21_600, Math.max(1, Math.ceil(seconds)))
    : 30;
}

function providerError(code: SecurityNotificationDeliveryError["code"]): SecurityNotificationDeliveryError {
  const retryable = code === "PROVIDER_UNAVAILABLE" ||
    code === "PROVIDER_TIMEOUT" || code === "PROVIDER_RATE_LIMITED" ||
    code === "DELIVERY_IN_PROGRESS";
  return new SecurityNotificationDeliveryError(
    code,
    retryable,
    code === "DELIVERY_IN_PROGRESS" ? 30 : undefined,
  );
}

export class DiscordDmNotificationProvider implements SecurityNotificationProvider {
  private readonly fetcher: typeof fetch;
  private readonly timeoutMs: number;
  private readonly nowSeconds: () => number;

  constructor(
    private readonly database: SecurityOutboxDatabase,
    private readonly config: DiscordDmProviderConfig,
  ) {
    this.fetcher = config.fetcher ?? fetch;
    this.timeoutMs = Number.isSafeInteger(config.timeoutMs)
      ? Math.min(30_000, Math.max(1_000, config.timeoutMs as number))
      : 10_000;
    this.nowSeconds = config.nowSeconds ?? (() => Math.floor(Date.now() / 1000));
  }

  private async request<T>(
    path: string,
    body: Record<string, unknown>,
  ): Promise<T> {
    const token = this.config.botToken;
    if (this.config.enabled !== "true" || !token || token.length > 512) {
      throw providerError("PROVIDER_UNAVAILABLE");
    }

    let response: Response;
    try {
      response = await this.fetcher(`${API_BASE}${path}`, {
        method: "POST",
        headers: {
          authorization: `Bot ${token}`,
          "content-type": "application/json",
          accept: "application/json",
        },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(this.timeoutMs),
      });
    } catch (error) {
      const name = error instanceof Error ? error.name : "";
      throw providerError(name === "AbortError" || name === "TimeoutError"
        ? "PROVIDER_TIMEOUT" : "PROVIDER_UNAVAILABLE");
    }

    if (response.status === 429) {
      const limit = await readLimitedJson<DiscordRateLimitBody>(response);
      throw new SecurityNotificationDeliveryError(
        "PROVIDER_RATE_LIMITED", true, retryAfterSeconds(response, limit),
      );
    }
    if (response.status >= 500) {
      throw providerError("PROVIDER_UNAVAILABLE");
    }
    if (!response.ok) {
      throw providerError("PROVIDER_REJECTED");
    }
    const parsed = await readLimitedJson<T>(response);
    if (!parsed || typeof parsed !== "object") {
      throw providerError("INVALID_PROVIDER_RESPONSE");
    }
    return parsed;
  }

  private async ledger(outboxId: string): Promise<DeliveryLedgerRow | null> {
    return this.database.prepare(
      `SELECT status, nonce, channel_id, message_id, error_code,
              updated_at, send_started_at
         FROM security_notification_delivery_attempts
        WHERE outbox_id = ? LIMIT 1`,
    ).bind(outboxId).first<DeliveryLedgerRow>();
  }

  private async updateLedger(
    outboxId: string,
    sql: string,
    values: unknown[],
  ): Promise<void> {
    const result = await this.database.prepare(sql).bind(...values).run();
    if (result.success === false || result.meta?.changes !== 1) {
      throw providerError("DELIVERY_OUTCOME_UNKNOWN");
    }
  }

  async deliver(
    event: SecurityOutboxEvent,
    idempotencyKey: string,
  ): Promise<{ providerReference?: string }> {
    const message = ALLOWED_EVENTS[event.eventType];
    if (!message || event.id !== idempotencyKey ||
        typeof event.aggregateId !== "string" ||
        event.aggregateId.length < 1 || event.aggregateId.length > 128) {
      throw providerError("PROVIDER_REJECTED");
    }
    if (this.config.enabled !== "true" || !this.config.botToken ||
        this.config.botToken.length > 512) {
      throw providerError("PROVIDER_UNAVAILABLE");
    }

    const recovery = await this.database.prepare(
      "SELECT account_id FROM account_recoveries WHERE recovery_id = ? LIMIT 1",
    ).bind(event.aggregateId).first<{ account_id: string }>();
    if (!recovery || typeof recovery.account_id !== "string") {
      throw providerError("PROVIDER_REJECTED");
    }

    const nonce = await stableNonce(idempotencyKey);
    const now = this.nowSeconds();
    if (!Number.isSafeInteger(now) || now <= 0) {
      throw providerError("PROVIDER_REJECTED");
    }

    await this.database.prepare(
      `INSERT OR IGNORE INTO security_notification_delivery_attempts
        (outbox_id, status, nonce, created_at, updated_at)
       VALUES (?, 'PREPARED', ?, ?, ?)`,
    ).bind(event.id, nonce, now, now).run();

    let ledger = await this.ledger(event.id);
    if (!ledger || ledger.nonce !== nonce) {
      throw providerError("DELIVERY_OUTCOME_UNKNOWN");
    }
    if (ledger.status === "SENT" && isSnowflake(ledger.message_id)) {
      return { providerReference: `discord-message:${ledger.message_id}` };
    }
    if (ledger.status === "SUPPRESSED") {
      return { providerReference: "suppressed-consent-or-identity" };
    }
    if (ledger.status === "FAILED") {
      throw providerError("PROVIDER_REJECTED");
    }
    if (ledger.status === "UNKNOWN") {
      throw providerError("DELIVERY_OUTCOME_UNKNOWN");
    }
    if (ledger.status === "SENDING") {
      if (now - (ledger.send_started_at ?? ledger.updated_at) <= STALE_SEND_SECONDS) {
        throw providerError("DELIVERY_IN_PROGRESS");
      }
      await this.updateLedger(
        event.id,
        `UPDATE security_notification_delivery_attempts
            SET status = 'UNKNOWN', error_code = 'STALE_SEND_OUTCOME_UNKNOWN',
                updated_at = ?
          WHERE outbox_id = ? AND status = 'SENDING'`,
        [now, event.id],
      );
      throw providerError("DELIVERY_OUTCOME_UNKNOWN");
    }

    const firstResolution = await resolveDiscordDmRecipient(
      this.database, recovery.account_id, now,
    );
    if (!firstResolution.recipient) {
      await this.updateLedger(
        event.id,
        `UPDATE security_notification_delivery_attempts
            SET status = 'SUPPRESSED', error_code = ?, updated_at = ?
          WHERE outbox_id = ? AND status = 'PREPARED'`,
        [firstResolution.suppressedReason, now, event.id],
      );
      return { providerReference: `suppressed-${firstResolution.suppressedReason}` };
    }

    let channel: DiscordChannelResponse;
    try {
      channel = await this.request<DiscordChannelResponse>(
        "/users/@me/channels",
        { recipient_id: firstResolution.recipient.recipientId },
      );
    } catch (error) {
      if (error instanceof SecurityNotificationDeliveryError && !error.retryable) {
        await this.updateLedger(
          event.id,
          `UPDATE security_notification_delivery_attempts
              SET status = 'FAILED', error_code = ?, updated_at = ?
            WHERE outbox_id = ? AND status = 'PREPARED'`,
          [error.code, now, event.id],
        );
      }
      throw error;
    }
    if (!isSnowflake(channel.id)) {
      await this.updateLedger(
        event.id,
        `UPDATE security_notification_delivery_attempts
            SET status = 'FAILED', error_code = 'INVALID_CHANNEL_RESPONSE', updated_at = ?
          WHERE outbox_id = ? AND status = 'PREPARED'`,
        [now, event.id],
      );
      throw providerError("INVALID_PROVIDER_RESPONSE");
    }

    const finalResolution = await resolveDiscordDmRecipient(
      this.database, recovery.account_id, now,
    );
    if (!finalResolution.recipient ||
        finalResolution.recipient.recipientId !== firstResolution.recipient.recipientId) {
      await this.updateLedger(
        event.id,
        `UPDATE security_notification_delivery_attempts
            SET status = 'SUPPRESSED', error_code = ?, updated_at = ?
          WHERE outbox_id = ? AND status = 'PREPARED'`,
        [finalResolution.suppressedReason ?? "IDENTITY_CHANGED", now, event.id],
      );
      return { providerReference: `suppressed-${finalResolution.suppressedReason ?? "IDENTITY_CHANGED"}` };
    }

    await this.updateLedger(
      event.id,
      `UPDATE security_notification_delivery_attempts
          SET status = 'SENDING', channel_id = ?, send_started_at = ?, updated_at = ?
        WHERE outbox_id = ? AND status = 'PREPARED'`,
      [channel.id, now, now, event.id],
    );

    let sent: DiscordMessageResponse;
    try {
      sent = await this.request<DiscordMessageResponse>(
        `/channels/${channel.id}/messages`,
        {
          content: message,
          nonce,
          enforce_nonce: true,
          allowed_mentions: { parse: [] },
        },
      );
    } catch (error) {
      if (error instanceof SecurityNotificationDeliveryError &&
          error.code === "PROVIDER_RATE_LIMITED") {
        await this.updateLedger(
          event.id,
          `UPDATE security_notification_delivery_attempts
              SET status = 'PREPARED', channel_id = NULL,
                  send_started_at = NULL, error_code = ?, updated_at = ?
            WHERE outbox_id = ? AND status = 'SENDING'`,
          [error.code, now, event.id],
        );
      } else if (error instanceof SecurityNotificationDeliveryError &&
          error.code === "PROVIDER_REJECTED") {
        await this.updateLedger(
          event.id,
          `UPDATE security_notification_delivery_attempts
              SET status = 'FAILED', error_code = ?, updated_at = ?
            WHERE outbox_id = ? AND status = 'SENDING'`,
          [error.code, now, event.id],
        );
      } else {
        await this.updateLedger(
          event.id,
          `UPDATE security_notification_delivery_attempts
              SET status = 'UNKNOWN', error_code = ?, updated_at = ?
            WHERE outbox_id = ? AND status = 'SENDING'`,
          [error instanceof SecurityNotificationDeliveryError ? error.code : "PROVIDER_UNAVAILABLE",
            now, event.id],
        );
        throw providerError("DELIVERY_OUTCOME_UNKNOWN");
      }
      throw error;
    }

    if (!isSnowflake(sent.id)) {
      await this.updateLedger(
        event.id,
        `UPDATE security_notification_delivery_attempts
            SET status = 'UNKNOWN', error_code = 'INVALID_MESSAGE_RESPONSE', updated_at = ?
          WHERE outbox_id = ? AND status = 'SENDING'`,
        [now, event.id],
      );
      throw providerError("DELIVERY_OUTCOME_UNKNOWN");
    }

    await this.updateLedger(
      event.id,
      `UPDATE security_notification_delivery_attempts
          SET status = 'SENT', message_id = ?, error_code = NULL, updated_at = ?
        WHERE outbox_id = ? AND status = 'SENDING'`,
      [sent.id, now, event.id],
    );
    return { providerReference: `discord-message:${sent.id}` };
  }
}
