package com.myclivebot.membership

/**
 * Completes device enrollment without losing the only recoverable copy of a
 * newly issued session. The pending request is cleared only after encrypted
 * session credentials have been durably committed.
 *
 * This coordinator is deliberately UI- and MainActivity-independent.
 */
class DeviceRegistrationCoordinator(
    private val registrationClient: DeviceRegistrationClient,
    private val pendingStore: PendingRegistrationStore,
    private val sessionStore: SessionTokenStore,
) {
    suspend fun registerAndPersist(
        login: NativeAuthClient.FinalizedLogin,
        label: String,
        appVersion: String,
    ): DeviceRegistrationClient.Result<SessionTokenStore.Credentials> {
        // A previous call may have reached the server while its response was lost.
        // Replay that exact request before attempting a new enrollment.
        val hadPendingRecord = pendingStore.hasPendingRecord()
        if (hadPendingRecord) {
            val savedRequest = pendingStore.read()
                ?: return DeviceRegistrationClient.Result.Failure(
                    "PENDING_REGISTRATION_EXPIRED_OR_UNAVAILABLE",
                    0,
                )
            // Never attach a previous account's recovered session to a new login.
            // The exact bootstrap credential is part of the encrypted request and
            // is compared before any replay or session persistence.
            when (classifyPendingRegistrationAccount(
                savedRequest.body,
                login.bootstrapCredential,
            )) {
                PendingRegistrationAccountCheck.MATCH -> Unit
                PendingRegistrationAccountCheck.MALFORMED -> {
                    pendingStore.clear()
                    return DeviceRegistrationClient.Result.Failure(
                        "PENDING_REGISTRATION_EXPIRED_OR_UNAVAILABLE",
                        0,
                    )
                }
                PendingRegistrationAccountCheck.MISMATCH ->
                    return DeviceRegistrationClient.Result.Failure(
                        "PENDING_REGISTRATION_ACCOUNT_MISMATCH",
                        0,
                    )
            }
        }
        val pending = registrationClient.retryPending(pendingStore)
        if (hadPendingRecord && pending == null) {
            return DeviceRegistrationClient.Result.Failure(
                "PENDING_REGISTRATION_EXPIRED_OR_UNAVAILABLE",
                0,
            )
        }
        val registered = when (pending) {
            is DeviceRegistrationClient.Result.Success -> pending.value
            is DeviceRegistrationClient.Result.Failure -> return pending
            null -> when (val fresh = registrationClient.register(
                login = login,
                label = label,
                appVersion = appVersion,
                pendingStore = pendingStore,
            )) {
                is DeviceRegistrationClient.Result.Success -> fresh.value
                is DeviceRegistrationClient.Result.Failure -> return fresh
            }
        }

        val credentials = SessionTokenStore.Credentials(
            deviceId = registered.deviceId,
            familyId = registered.familyId,
            sessionId = registered.sessionId,
            accessToken = registered.accessToken,
            refreshToken = registered.refreshToken,
            accessExpiresAt = registered.accessExpiresAt,
            refreshIdleExpiresAt = registered.refreshIdleExpiresAt,
            absoluteExpiresAt = registered.absoluteExpiresAt,
        )
        if (!sessionStore.save(credentials)) {
            // Keep the encrypted pending request so a retry can recover the
            // same server response instead of consuming another bootstrap.
            return DeviceRegistrationClient.Result.Failure(
                "SESSION_STORAGE_FAILED",
                0,
            )
        }

        pendingStore.clear()
        return DeviceRegistrationClient.Result.Success(credentials)
    }
}


private val BOOTSTRAP_FIELD = Regex("\\\"bootstrapCredential\\\"\\s*:\\s*\\\"([A-Za-z0-9_-]{43})\\\"")
private val BOOTSTRAP_CREDENTIAL = Regex("^[A-Za-z0-9_-]{43}$")

internal enum class PendingRegistrationAccountCheck {
    MATCH,
    MISMATCH,
    MALFORMED,
}

/** Pure account-binding check, kept separate so the safety boundary is unit-testable. */
internal fun classifyPendingRegistrationAccount(
    encryptedRequestBody: String,
    currentBootstrapCredential: String,
): PendingRegistrationAccountCheck {
    // The request body is generated locally and encrypted before storage.
    // Avoid android.jar org.json stubs so this security check is JVM-testable.
    val matches = BOOTSTRAP_FIELD.findAll(encryptedRequestBody).toList()
    if (matches.size != 1) return PendingRegistrationAccountCheck.MALFORMED
    val pendingBootstrap = matches.single().groupValues[1]
    if (!pendingBootstrap.matches(BOOTSTRAP_CREDENTIAL)) {
        return PendingRegistrationAccountCheck.MALFORMED
    }

    return if (pendingBootstrap == currentBootstrapCredential) {
        PendingRegistrationAccountCheck.MATCH
    } else {
        PendingRegistrationAccountCheck.MISMATCH
    }
}
