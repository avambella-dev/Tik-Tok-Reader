/**
 * Discord DM adapter for durable security notifications.
 *
 * Disabled unless SECURITY_DISCORD_DM_DELIVERY_ENABLED === "true" and a bot
 * token is present. Recipients are resolved from the recovery aggregate and
 * revalidated immediately before message creation. No event payload or
 * user-controlled text is ever sent to Discord.
 *
 * Discord nonce enforcement only deduplicates messages within a short recent
 * window; the outbox remains at-least-once across longer outages.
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
}

interface DiscordChannelResponse { id?: unknown; }
interface DiscordMessageResponse { id?: unknown; }
interface DiscordRateLimitBody { retry_after?: unknown; }

const API_BASE = "https://discord.com/api/v10";
const MAX_RESPONSE_BYTES = 16_384;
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

export class DiscordDmNotificationProvider implements SecurityNotificationProvider {
  private readonly fetcher: typeof fetch;
  private readonly timeoutMs: number;

  constructor(
    private readonly database: SecurityOutboxDatabase,
    private readonly config: DiscordDmProviderConfig,
  ) {
    this.fetcher = config.fetcher ?? fetch;
    this.timeoutMs = Number.isSafeInteger(config.timeoutMs)
      ? Math.min(30_000, Math.max(1_000, config.timeoutMs as number))
      : 10_000;
  }

  private async request<T>(
    path: string,
    body: Record<string, unknown>,
  ): Promise<T> {
    const token = this.config.botToken;
    if (this.config.enabled !== "true" || !token || token.length > 512) {
      throw new SecurityNotificationDeliveryError("PROVIDER_UNAVAILABLE", true);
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
      throw new SecurityNotificationDeliveryError(
        name === "AbortError" || name === "TimeoutError"
          ? "PROVIDER_TIMEOUT" : "PROVIDER_UNAVAILABLE",
        true,
      );
    }

    if (response.status === 429) {
      const limit = await readLimitedJson<DiscordRateLimitBody>(response);
      throw new SecurityNotificationDeliveryError(
        "PROVIDER_RATE_LIMITED",
        true,
        retryAfterSeconds(response, limit),
      );
    }
    if (response.status >= 500) {
      throw new SecurityNotificationDeliveryError("PROVIDER_UNAVAILABLE", true);
    }
    if (!response.ok) {
      throw new SecurityNotificationDeliveryError("PROVIDER_REJECTED", false);
    }
    const parsed = await readLimitedJson<T>(response);
    if (!parsed || typeof parsed !== "object") {
      throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
    }
    return parsed;
  }

  async deliver(
    event: SecurityOutboxEvent,
    idempotencyKey: string,
  ): Promise<{ providerReference?: string }> {
    const message = ALLOWED_EVENTS[event.eventType];
    if (!message || event.id !== idempotencyKey ||
        typeof event.aggregateId !== "string" ||
        event.aggregateId.length < 1 || event.aggregateId.length > 128) {
      throw new SecurityNotificationDeliveryError("PROVIDER_REJECTED", false);
    }

    const recovery = await this.database.prepare(
      "SELECT account_id FROM account_recoveries WHERE recovery_id = ? LIMIT 1",
    ).bind(event.aggregateId).first<{ account_id: string }>();
    if (!recovery || typeof recovery.account_id !== "string") {
      throw new SecurityNotificationDeliveryError("PROVIDER_REJECTED", false);
    }

    const firstResolution = await resolveDiscordDmRecipient(
      this.database, recovery.account_id,
    );
    if (!firstResolution.recipient) {
      return { providerReference: `suppressed-${firstResolution.suppressedReason}` };
    }

    const channel = await this.request<DiscordChannelResponse>(
      "/users/@me/channels",
      { recipient_id: firstResolution.recipient.recipientId },
    );
    if (!isSnowflake(channel.id)) {
      throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
    }

    // Consent and the linked Discord identity are checked again after channel
    // creation, as close as possible to the irreversible message operation.
    const finalResolution = await resolveDiscordDmRecipient(
      this.database, recovery.account_id,
    );
    if (!finalResolution.recipient ||
        finalResolution.recipient.recipientId !== firstResolution.recipient.recipientId) {
      return { providerReference: `suppressed-${finalResolution.suppressedReason ?? "IDENTITY_CHANGED"}` };
    }

    const nonce = await stableNonce(idempotencyKey);
    const sent = await this.request<DiscordMessageResponse>(
      `/channels/${channel.id}/messages`,
      {
        content: message,
        nonce,
        enforce_nonce: true,
        allowed_mentions: { parse: [] },
      },
    );
    if (!isSnowflake(sent.id)) {
      throw new SecurityNotificationDeliveryError("INVALID_PROVIDER_RESPONSE", false);
    }
    return { providerReference: `discord-message:${sent.id}` };
  }
}
