# LocalBridge Security Design

Status: Windows pairing and OBS-source implementation is in progress on `login-acceso`. Pairing, handshake, event delivery, bulk revocation, active-session expiry, the eight-peer connection cap, the pairing endpoint's 12-requests-per-minute limit, and HTTP method/content-type/Host validation are covered by automated tests. Windows CI run `49016488628` and Android CI run `49016488666` both passed on commit `64929e2`; Windows tests and MSI/EXE packaging succeeded, and Android unit tests plus the debug APK build succeeded. Release attachment was skipped as intended on this branch. Real OBS/CEF compatibility is not verified. Android LocalBridge remains unchanged and unauthenticated.
Scope: Android and Windows LocalBridge in `login-acceso` only.
This document does not authorize deployment, LAN exposure, or changes to `main`.

## Implementation status

The following Windows components have now been added on `login-acceso`:

- In-memory credential lifecycle: 128-bit one-use pairing codes (2-minute expiry, five failed attempts maximum), 256-bit opaque sessions (12-hour expiry), an eight-session cap, expiry pruning, shutdown invalidation, and active-connection expiry enforcement. The WebSocket server also caps authenticated peers at eight, preventing one valid session cookie from opening unlimited simultaneous connections.
- Loopback HTTP pairing service on `127.0.0.1:8766`: exact Host and Origin checks, POST-only JSON exchange, 1 KiB request-body bound, 12 pairing requests per minute, generic failure responses, no-store headers, and a per-response CSP nonce.
- Session cookie: host-only, `HttpOnly`, `SameSite=Strict`, `Path=/ws`, 12-hour Max-Age. It is not embedded in the page or placed in a URL or JavaScript storage. `Secure` is intentionally not asserted for plain HTTP loopback pending exact OBS/CEF validation.
- Windows WebSocket handshake checks exact Host, exact app-page Origin, `/ws` path, loopback peer address, and a valid session cookie before `onOpen`. Peer registration and `bridge_ready` occur only after this callback succeeds.
- Windows Settings exposes pairing-code generation/copy, the OBS Browser Source URL, and a confirmation-protected control to revoke every active OBS session. Revocation immediately disconnects connected peers, invalidates their cookies, and discards any outstanding pairing code; a fresh code is required. The served page can pair, reconnect with its HttpOnly cookie, and render LIVE comment text without inserting untrusted content as HTML.
- Automated tests cover credential lifecycle and remaining session lifetime, pairing response/cookie attributes, foreign-Origin rejection (including a valid cookie), missing/malformed-cookie rejection before `onOpen`, page secret non-disclosure, empty/oversized request rejection, authenticated `bridge_ready` and comment delivery, bulk session revocation (including pending pairing-code invalidation), peer disconnection after revocation and expiry, enforcement of the eight-peer cap (eight accepted peers; the ninth is closed without `bridge_ready`), and rate limiting (12 invalid pairing attempts return the generic unauthorized response; the 13th request in the window is rejected with HTTP 429). A dedicated HTTP validation integration test also verifies that unsupported methods, wrong content types, and a foreign Host are rejected without consuming a valid pairing code. Windows and Android CI both passed on commit `64929e2`.

Important limitations:
- No real OBS Browser Source/CEF test has been completed. Do not call this OBS-compatible yet.
- Android has not been modified by this stage; its current LocalBridge behavior must not be considered secured by the Windows implementation.
- Sessions are held in memory and are all invalidated when the Windows bridge stops. Active WebSocket peers are disconnected when their session's 12-hour lifetime elapses. Revocation is currently global (all OBS sessions), not per-client. Real OBS/CEF validation is still pending.
- The app remains loopback-only. No LAN listener, Worker deployment, production change, or merge to `main` is included.

## 1. Current behavior and security objective

Both applications currently host a WebSocket server on `127.0.0.1:8765`. A connection is added to the peer set and receives `bridge_ready` immediately in `onOpen`. Windows publishes LIVE comment metadata (including display name, text, avatar URL and moderation/follower flags). Android publishes LIVE comment/statistics events. Loopback binding prevents direct LAN listening but does not authenticate local clients or protect data from another process/browser context on the same device.

Objective: preserve loopback-only transport and existing event names/payloads while ensuring that no peer is registered, receives `bridge_ready`, or receives LIVE data before authentication succeeds.

## 2. Windows + OBS pairing flow (target design)

1. Tik Tok Reader creates a cryptographically random, short-lived pairing code (minimum 128 bits of entropy; a human-entry representation may be grouped for readability). It is displayed only in the app and expires after 2 minutes.
2. The user adds the app-served local overlay/pairing page as an OBS Browser Source. The HTTP service binds only to `127.0.0.1` and accepts only the exact loopback Host value for its configured port.
3. The page submits the code to a same-origin pairing endpoint using POST. The endpoint requires the exact app-served Origin, an expected content type, a bounded request body, rate limiting, and a one-use code.
4. On success, the server invalidates the pairing code and issues an opaque, cryptographically random session cookie. The cookie is host-only, `HttpOnly`, `SameSite=Strict`, scoped to the WebSocket path, and has a bounded lifetime. It is never put in a URL, HTML, JavaScript storage, or logs.
5. The page opens the WebSocket on the same loopback host. The browser attaches the cookie automatically. The WebSocket handshake is accepted only when both the cookie is valid and the Origin exactly matches the app-served overlay origin.
6. Only after successful handshake authentication is the peer registered and sent `bridge_ready`. Existing event names and payload schemas remain unchanged.
7. The app can revoke the session. App shutdown invalidates all in-memory sessions. A new app process requires pairing again unless a later, separately reviewed persistence design is adopted.

### Cookie and origin caveats

- The local page and WebSocket must use the same host spelling (prefer `127.0.0.1`, not a mixture of `localhost` and the numeric address) so host-only cookie behavior is predictable.
- The HTTP page origin includes its own port. The WebSocket server must compare the exact expected Origin, including scheme, host, and HTTP page port; it must not trust arbitrary loopback origins.
- `Secure` is not assumed for plain HTTP loopback. Browser-specific secure-context exceptions must be verified against the actual OBS/CEF build before changing transport policy.
- `SameSite` and cookie persistence behavior must be tested in the exact OBS Browser Source CEF version. Do not claim OBS compatibility based only on a normal desktop browser.
- OBS Browser Source may unload/reload when hidden or refreshed. Reconnection must be supported without weakening authentication. The session lifetime and refresh/re-pair UX must be tested.
- OBS profile cookie storage is not a hardware-backed secret store. This design protects against untrusted web origins and unauthenticated local WebSocket clients; it does not protect against malware or another process running as the same OS user.

## 3. HTTP service hardening

- Bind only to `127.0.0.1`; never bind to `0.0.0.0`, `::`, Wi-Fi, or a public interface.
- Enforce an exact Host allowlist and exact Origin allowlist. Reject absent or unexpected Origin on browser-only pairing routes.
- Use fixed routes and methods; reject unknown paths/methods. Do not expose filesystem paths or arbitrary file serving.
- Pairing endpoint: one-use code, constant-time verifier comparison where applicable, short expiry, bounded attempts, per-source and global rate limits, and generic failure responses.
- Bound request/response sizes, connection counts, header sizes, and handshake duration. Apply no-store and restrictive content security policy headers to the pairing page.
- Never log pairing codes, cookies, authorization headers, or comment text.
- No CORS wildcard, JSONP, URL token, permanent JavaScript-readable token, or unauthenticated fallback.
- Host/Origin checks are defense in depth, not a replacement for the opaque cookie. Non-browser local clients can forge Origin headers but still must possess a valid session cookie.

## 4. WebSocket handshake and peer lifecycle

- Validate authentication in the server-side handshake callback available in the pinned Java-WebSocket dependency.
- Reject invalid, expired, revoked, or missing credentials before the connection reaches `onOpen`.
- Do not add unauthenticated connections to `peers`; do not send `bridge_ready`; do not send status or LIVE events to them.
- On close/revocation/expiry, remove the peer and invalidate the session as appropriate.
- Keep inbound command allowlist limited to the existing harmless `ping` and `status` behavior unless a separately reviewed feature requires more.
- Preserve backpressure and safe broadcast behavior; one failing peer must not affect LIVE processing or other peers.

## 5. Android scope

Android also remains bound to `127.0.0.1:8765`, but its loopback interface is the phone itself. An OBS process on a PC cannot connect to the phone's loopback address. Therefore Android must not advertise its bridge as directly reachable by desktop OBS and must not be changed to bind to LAN as a shortcut.

Android should use a separately implemented local-client pairing mechanism appropriate to Android-hosted clients. It must have equivalent properties: one-use short-lived pairing, random opaque credential, handshake authentication before peer registration, revocation, bounded resources, and no secret in URLs/logs/browser-readable persistent storage. Android Keystore may protect app-side persistent key material if persistence is later needed; session cookies for a desktop browser are not assumed to be portable to Android.

## 6. Compatibility and migration

- Preserve the current WebSocket port and existing event names/payload shapes during the first secure rollout.
- Existing unauthenticated OBS overlays and scripts will stop receiving events once enforcement is enabled. There must be a documented migration to the app-served pairing URL and explicit re-pairing instructions.
- Do not retain an unauthenticated compatibility mode in release builds. If a temporary development-only bypass is ever needed, it must be compile-time gated, unavailable in release, and separately tested.
- Do not expose Android LocalBridge to LAN to preserve a desktop overlay workflow.

## 7. Required automated tests before merge

1. Missing cookie rejected during handshake; no peer registration and no `bridge_ready`.
2. Invalid, malformed, expired, and revoked cookie rejected.
3. Correct cookie + exact Origin accepted.
4. Correct cookie + missing, null, malformed, or foreign Origin rejected.
5. Pairing code is one-use, expires, and is rate-limited after repeated failures. The 12/minute limit is covered by a Windows integration test.
6. Pairing endpoint rejects wrong Host, wrong Origin, wrong method, oversized body, and unsupported content type.
7. Cookie is never returned in page source or JavaScript-readable response data.
8. Unauthenticated peers never receive comments, status, statistics, or bridge lifecycle events.
9. Authenticated peers receive unchanged event names and payload schemas.
10. Global revocation and server stop close or invalidate active peers; reconnect after OBS source reload requires a still-valid session.
11. A peer that fails to send/receive does not block LIVE processing or other peers.
12. Android and Windows tests prove loopback-only binding and equivalent authentication-before-registration semantics.

## 8. Required manual compatibility tests

- Record the exact OBS version and embedded CEF version used for testing.
- Pair through an OBS Browser Source, confirm cookie is attached to WebSocket handshake, then verify authenticated events.
- Hide/show, refresh, close/reopen OBS, restart Tik Tok Reader, and restart Windows; document whether re-pairing is required.
- Verify behavior with multiple Browser Sources and multiple OBS profiles.
- Confirm that a remote webpage, a local file overlay with `Origin: null`, and an unrelated local web server cannot authenticate.
- Confirm that the app remains functional if the optional HTTP pairing service fails to start.

## 9. Implementation order

1. Implement and unit-test a platform-neutral authentication policy/token lifecycle without changing broadcast behavior.
2. Implement Windows loopback HTTP pairing service and OBS page; add exact Host/Origin validation and bounded endpoints.
3. Integrate cookie validation into the Windows Java-WebSocket handshake; move peer registration to the authenticated path.
4. Add Windows integration tests and run the Windows CI workflow.
5. Verify against real OBS/CEF before calling the flow OBS-compatible.
6. Design and implement Android local-client pairing separately; run Android CI.
7. Update user-facing integration documentation only after the tested URL and UX exist.

No deployment, production configuration, LAN exposure, `main` merge, or changes to the security architecture master document are included in this work item.
