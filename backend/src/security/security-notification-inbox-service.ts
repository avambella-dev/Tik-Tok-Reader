/**
 * Account-scoped security inbox storage.
 *
 * The caller must supply accountId from a verified server-side session only.
 * Notification bodies are intentionally not stored or returned; the client
 * renders a fixed localized message from notification_type.
 */
export interface SecurityInboxStatement {
  bind(...values: unknown[]): SecurityInboxStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
export interface SecurityInboxDatabase {
  prepare(query: string): SecurityInboxStatement;
}
export interface SecurityInboxNotification {
  id: string;
  notificationType: string;
  status: "PENDING" | "SENT" | "FAILED" | "CANCELLED";
  createdAt: number;
  sentAt: number | null;
  readAt: number | null;
}
interface NotificationRow {
  id: string;
  notification_type: string;
  status: SecurityInboxNotification["status"];
  created_at: number;
  sent_at: number | null;
  read_at: number | null;
}
export interface SecurityInboxResult {
  notifications: SecurityInboxNotification[];
  unreadCount: number;
}

function validAccountId(value: string): boolean {
  return typeof value === "string" && value.length >= 1 && value.length <= 128;
}

/** Lists only notifications whose recovery belongs to the authenticated account. */
export async function listSecurityNotifications(
  database: SecurityInboxDatabase,
  accountId: string,
): Promise<SecurityInboxResult> {
  if (!validAccountId(accountId)) throw new TypeError("INVALID_ACCOUNT_ID");
  const [rows, unread] = await Promise.all([
    database.prepare(
      `SELECT n.id, n.notification_type, n.status, n.created_at, n.sent_at, n.read_at
         FROM recovery_notifications n
         JOIN account_recoveries r ON r.recovery_id = n.recovery_id
        WHERE r.account_id = ?
        ORDER BY n.created_at DESC, n.id DESC
        LIMIT 50`,
    ).bind(accountId).all<NotificationRow>(),
    database.prepare(
      `SELECT COUNT(*) AS count
         FROM recovery_notifications n
         JOIN account_recoveries r ON r.recovery_id = n.recovery_id
        WHERE r.account_id = ? AND n.read_at IS NULL`,
    ).bind(accountId).first<{ count: number }>(),
  ]);
  if (!unread || !Number.isSafeInteger(unread.count) || unread.count < 0) {
    throw new Error("SECURITY_INBOX_READ_FAILED");
  }
  return {
    notifications: (rows.results ?? []).map(row => ({
      id: row.id,
      notificationType: row.notification_type,
      status: row.status,
      createdAt: row.created_at,
      sentAt: row.sent_at,
      readAt: row.read_at,
    })),
    unreadCount: unread.count,
  };
}

/** Marks one notification read without allowing cross-account access or resets. */
export async function markSecurityNotificationRead(
  database: SecurityInboxDatabase,
  accountId: string,
  notificationId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<{ found: boolean; alreadyRead: boolean }> {
  if (!validAccountId(accountId) ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(notificationId) ||
      !Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new TypeError("INVALID_SECURITY_NOTIFICATION_INPUT");
  }
  const update = await database.prepare(
    `UPDATE recovery_notifications
        SET read_at = ?
      WHERE id = ? AND read_at IS NULL
        AND EXISTS (
          SELECT 1 FROM account_recoveries r
           WHERE r.recovery_id = recovery_notifications.recovery_id
             AND r.account_id = ?
        )`,
  ).bind(nowSeconds, notificationId, accountId).run();
  if (update.success === false) throw new Error("SECURITY_INBOX_WRITE_FAILED");
  if (update.meta?.changes === 1) return { found: true, alreadyRead: false };

  const existing = await database.prepare(
    `SELECT n.read_at
       FROM recovery_notifications n
       JOIN account_recoveries r ON r.recovery_id = n.recovery_id
      WHERE n.id = ? AND r.account_id = ?`,
  ).bind(notificationId, accountId).first<{ read_at: number | null }>();
  if (!existing) return { found: false, alreadyRead: false };
  return { found: true, alreadyRead: existing.read_at !== null };
}
