# Preparación segura de Cloudflare y Discord

Este documento registra la preparación de infraestructura. La existencia de recursos en Cloudflare no significa que el backend real esté conectado ni que Discord esté configurado.

## Estado actual

**Actualización de implementación (rama `login-acceso`):** el callback Discord, las rutas nativas, el registro de dispositivo y `POST /v1/membership/lease` están conectados en el código y cubiertos por CI. El lease requiere access token, solicitud ECDSA P-256 firmada por el dispositivo, nonce de un solo uso, membresía vigente en D1 y una clave ES256 registrada y firmada por la raíz offline. Las rutas son Staging-only y no se han desplegado. La emisión de lease seguirá cerrada hasta generar/configurar claves y registrar la clave pública firmada en D1. El refresh continúa cerrado por defecto y exige `SESSION_REFRESH_ENDPOINT_ENABLED=true`.

- Worker Staging creado en Cloudflare: `tik-tok-reader-membership-staging`, disponible en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/`. En este momento sigue ejecutando el ejemplo inicial Hello World del panel.
- D1 Staging creada: `tik-tok-reader-membership-staging`.
- La configuración local del repositorio `wrangler.jsonc` registra el binding D1 `DB` con el ID confirmado de Staging.
- Las migraciones todavía no se han aplicado a la base remota; no crear tablas manualmente desde el panel.
- Durable Objects: arquitectura prevista; clases y bindings aún no implementados.
- Discord OAuth Staging: Client ID, Client Secret, Guild ID y Required Role ID están configurados como variables/secretos del entorno según el inventario de infraestructura; callback configurado en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`. No incluir aquí valores secretos.
- Login nativo, registro inicial de dispositivo y emisión de Membership Lease: servicios/rutas implementados en la rama, pero no desplegados ni habilitados remotamente. CI valida JWS ES256 y la resolución FREE/FULL/GUEST/CUSTOM. No se han generado claves operativas, no existe todavía un registro de clave firmado insertado en D1 remoto y Android aún no verifica/almacena leases.
- Secretos: ninguno debe añadirse al repositorio, APK o historial de Git.

## Recursos Staging confirmados

| Recurso | Valor |
| --- | --- |
| Worker | `tik-tok-reader-membership-staging` |
| Worker URL | `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/` |
| D1 database | `tik-tok-reader-membership-staging` |
| D1 Database ID | `55ee6e21-088d-4e6b-9c7d-0850bd3348a4` |
| D1 binding | `DB` |

El Database ID es un identificador de recurso, no un secreto. Los tokens y claves privadas nunca se registran aquí.

## Orden de preparación

### 1. Mantener Staging separado

- Usar el Worker y D1 anteriores exclusivamente para pruebas.
- No configurar recursos de producción en este archivo.
- No conectar el pipeline LIVE ni almacenar cookies, comentarios, regalos, likes o contenido TTS en este backend.

### 2. Configurar Wrangler

- `wrangler.jsonc` es la configuración concreta de Staging para el backend.
- `wrangler.example.jsonc` permanece como plantilla sin IDs reales.
- Antes de desplegar el código del repositorio, verificar desde el equipo de desarrollo que Wrangler apunta al Worker y D1 de Staging:
  ```sh
  npx wrangler whoami
  npx wrangler d1 list
  npx wrangler deployments list
  ```
- No ejecutar todavía `wrangler deploy` ni aplicar migraciones hasta revisar el destino, el código Worker y las pruebas.

### 3. Migraciones D1

El repositorio contiene actualmente las migraciones `0001_initial.sql` a `0008_membership_lease_integrity.sql`. La CI las valida en una base SQLite efímera, incluidas restricciones, índices y triggers de sesiones, registro de dispositivos, policy versions, signing key registry y emisión de leases. La última CI backend verificada (run `48255196790`, commit `1c65116d2fc6d13806ed747b33eb7e9f7807a65d`) terminó SUCCESS: TypeScript strict, 140/140 pruebas y ocho migraciones/35 tablas requeridas validadas. Incluye generación y verificación de claves de firma, así como inventario y revocación de dispositivos con ECDSA P-256 y SQLite. Esto no significa que estén aplicadas en D1 remoto.

La migración inicial está en `migrations/0001_initial.sql`. Antes de aplicarla remotamente:
1. Revisar el SQL y los cambios esperados.
2. Confirmar que el destino es `tik-tok-reader-membership-staging`.
3. Ejecutar primero una simulación/revisión cuando Wrangler lo permita.
4. Aplicar la migración únicamente a Staging y verificar las tablas resultantes.

No crear tablas manualmente desde el dashboard, porque se perdería la trazabilidad de migraciones.

### 4. Durable Objects

Agregar Durable Objects cuando sus clases, migraciones de namespace y pruebas estén implementadas. No crear bindings vacíos ni inventar IDs.

### 5. Discord Developer Portal y OAuth Staging

1. La configuración de Staging ya utiliza el Client ID, Client Secret, Guild ID y Required Role ID del inventario de infraestructura.
2. Redirect URI configurada: `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`.
3. Mantener Authorization Code + PKCE. El Client Secret nunca se incluye en Android.
4. El callback verifica scopes `identify` y `guilds.members.read`, issuer, state, cookie de navegador, identidad y rol requerido.
5. No cambiar la URI ni los scopes sin actualizar la configuración de Discord y las pruebas de integración.
6. No se requiere un Discord Bot Token para el flujo OAuth implementado actualmente.

### 6. Inventario de configuración

**Valores de configuración (no son contraseñas):**
- `APP_ENV`: `staging` o `production`.
- `SESSION_REFRESH_ENDPOINT_ENABLED`: solo `true` para habilitar explícitamente la ruta de refresh después de aprobar integración y pruebas en Staging; mantener ausente o `false` mientras esté en desarrollo.
- `DISCORD_CLIENT_ID`: Client ID de la aplicación.
- `DISCORD_GUILD_ID`: ID del servidor Discord autorizado.
- `DISCORD_REQUIRED_ROLE_ID`: ID del rol requerido para completar OAuth (no equivale por sí solo a conceder membresía FULL).
- `API_PUBLIC_ORIGIN`: origen HTTPS real del Worker.
- `ANDROID_APP_LINK_HOST`: host HTTPS verificado para App Links.
- `LEASE_SIGNING_KEY_ID`: identificador `kid` de la clave operativa ES256 activa en Staging.
- `LEASE_ROOT_PUBLIC_KEY_JWK`: JWK pública P-256 de la raíz offline; es pública, no es secreto y debe coincidir con la raíz incorporada en Android.

**Secretos que solo existirán en Cloudflare Worker Secrets:**
- `DISCORD_CLIENT_SECRET`: secreto OAuth de la aplicación.
- `LEASE_SIGNING_PRIVATE_KEY_PEM`: clave privada operativa P-256 en formato PKCS#8 PEM para firmar leases. Nunca es la clave privada raíz.
- `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`: clave independiente de 32 bytes (Base64URL) para cifrar respuestas idempotentes de refresh y del registro inicial de dispositivo; no reutilizar secretos OAuth ni claves Lease.
- `DEVICE_RATE_LIMIT_PEPPER`: secreto aleatorio independiente (mínimo 32 bytes) para seudonimizar buckets de rate limit de operaciones de dispositivo y registro por IP; no reutilizar la clave de cifrado de idempotencia.
- `DISCORD_BOT_TOKEN`: solo si finalmente se elige verificación de roles mediante bot. Si no se usa ese método, no se crea.

El código de emisión ya consume `LEASE_SIGNING_PRIVATE_KEY_PEM`, `LEASE_SIGNING_KEY_ID` y `LEASE_ROOT_PUBLIC_KEY_JWK`, pero el endpoint permanece sin disponibilidad operativa hasta que se creen las claves y se registre en D1 la clave pública con root signature válida. `LEASE_ROOT_PUBLIC_KEY_JWK` y `LEASE_SIGNING_KEY_ID` son variables públicas/configuración; solo la clave operativa privada va a Worker Secrets. La clave privada raíz se mantiene offline y nunca se carga en Cloudflare, GitHub Actions o Android.

### 7. Cargar secretos cuando el Worker y el código estén listos

Desde `backend/`, Wrangler permite cargar un secreto con:

```sh
npx wrangler secret put DISCORD_CLIENT_SECRET
npx wrangler secret put LEASE_SIGNING_PRIVATE_KEY_PEM
npx wrangler secret put SESSION_IDEMPOTENCY_ENCRYPTION_KEY
npx wrangler secret put DEVICE_RATE_LIMIT_PEPPER
```

Solo ejecutar el comando del bot si se eligió y configuró la estrategia basada en bot:

```sh
npx wrangler secret put DISCORD_BOT_TOKEN
```

**Advertencia:** `wrangler secret put` crea una nueva versión del Worker y puede desplegarla inmediatamente. Por eso no se ejecuta durante esta fase de preparación. Para desarrollo local, copiar el ejemplo a `.dev.vars`, reemplazar los valores en el equipo local y nunca compartir ni confirmar ese archivo.

### 8. Cadena de confianza de Membership Lease

1. Generar offline una raíz P-256 y conservar su clave privada en almacenamiento frío, fuera de GitHub/Cloudflare.
2. Generar una clave operativa P-256 independiente para Staging; exportar su privada PKCS#8 PEM solo para cargarla como Worker Secret.
3. Firmar con la raíz el registro canónico de la clave pública operativa (environment, kid, ES256, JWK pública, valid_from, valid_until) y cargar la fila en `signing_key_registry` después de aplicar la migración 0008.
4. Configurar `LEASE_ROOT_PUBLIC_KEY_JWK` y `LEASE_SIGNING_KEY_ID` como variables Staging; cargar `LEASE_SIGNING_PRIVATE_KEY_PEM` como Worker Secret solo durante una ventana de despliegue autorizada.
5. La raíz pública debe ser la misma que Android incorpora como trust anchor. No copiar la privada raíz al Worker ni al APK.
6. Rotación: retirar K1 y activar K2 mediante una operación transaccional auditada; no reactivar claves retiradas/revocadas.

No se han generado ni cargado estas claves todavía. No ejecutar comandos `wrangler secret put` en esta fase porque pueden crear una versión/despliegue del Worker.

### 9. Controles antes de cualquier despliegue

- Verificar que el entorno seleccionado sea Staging.
- Revisar los IDs de cuenta, Worker, D1, Durable Objects, Guild y roles.
- Confirmar el dominio HTTPS, Redirect URI y App Links.
- Confirmar que todos los secretos requeridos existen sin imprimir sus valores.
- Ejecutar typecheck, pruebas de política, pruebas de rutas y validación de migraciones.
- Comprobar que `/health` no exponga datos internos y que las rutas protegidas sigan cerradas hasta completar sus controles.
- No tocar el pipeline LIVE ni introducir cookies/eventos TikTok en este backend.

## Lo que nunca debes enviar por chat o guardar en Git

Client Secret, Bot Token, Cloudflare API Token, claves privadas, recovery codes, refresh tokens o archivos reales `.dev.vars`/`.env`. Si alguno se expone accidentalmente, revocarlo/rotarlo desde el proveedor.


La suite `npm test` aplica las ocho migraciones en SQLite en memoria y cubre rotación, idempotencia, rollback, concurrencia, anti-replay, registro atómico de dispositivos y emisión de Membership Lease. No sustituye la prueba contra Cloudflare D1 remoto.


La suite SQLite también ejecuta el handler HTTP de refresh con firma ECDSA P-256 real y valida nonce, rate limit, rotación, retry idempotente y replay. No sustituye la prueba contra Cloudflare D1 remoto ni contra un Worker desplegado.

### 10. Generadores offline de claves ES256

Los scripts `scripts/generate-lease-root.mjs` y `scripts/generate-lease-signing-key.mjs` están cubiertos por la CI. El primero genera la raíz P-256; el segundo crea una clave operativa por entorno, firma su registro público con la raíz y produce el SQL público y el PEM operativo separado. La raíz privada permanece offline. Los artefactos se crean con escritura exclusiva y permisos restringidos, y `secure-output/` está excluido de Git.

La CI corrigió y validó el manejo de `KeyObject` público en el generador operativo: 136/136 pruebas aprobadas en el run 48254345428. **No se han generado claves reales ni cargado secretos.** La generación real debe hacerse localmente en un equipo seguro, después de revisar la ruta de salida y el resguardo de la clave raíz.
### 11. Inventario y revocación de dispositivos

El código incluye `GET /v1/devices` y `POST /v1/devices/{deviceId}/revoke`. Ambos requieren access token válido, firma del dispositivo activo, timestamp y nonce de un solo uso. La revocación afecta dispositivo, claves, sesiones y Membership Leases en una sola operación D1 y crea un registro de auditoría.

Mantener `DEVICE_MANAGEMENT_ENDPOINT_ENABLED` desactivado. Antes de habilitarlo en Staging, completar integración Android, revisar pruebas de extremo a extremo contra el Worker desplegado y verificar que el hostname, `APP_ENV`, D1 y secretos correspondan exclusivamente a Staging. No habilitar el endpoint solo porque CI SQLite haya pasado.

La revocación remota no puede alcanzar inmediatamente un dispositivo desconectado; un lease offline ya emitido puede seguir siendo válido hasta su expiración, con máximo de 24 horas y límites adicionales de sesión/membresía/clave.

### 12. Rotación de claves de dispositivos

Se añadieron las rutas POST /v1/devices/key-rotation/challenge y POST /v1/devices/key-rotation/complete. La primera emite un reto de 256 bits ligado a la cuenta y al dispositivo, con TTL de 120 segundos. La segunda exige la solicitud autenticada por K1 y una prueba de posesión ECDSA P-256 firmada por K2.

La migración 0009_device_key_rotation_atomicity.sql registra la operación y permite completar en un único D1 batch: consumir reto, reemplazar K1, activar K2, actualizar la clave vigente del dispositivo, invalidar Membership Leases vinculados a K1 y registrar auditoría. La respuesta puede recuperarse de forma idempotente mediante el mismo cuerpo, K2 activa y un nonce HTTP nuevo.

**Mantener DEVICE_KEY_ROTATION_ENDPOINT_ENABLED desactivado.** No aplicar la migración 0009 a D1 remoto ni desplegar el Worker sin autorización expresa. Antes de habilitar el flujo, integrar Android Keystore para generar y persistir K2 antes de enviar la solicitud, y verificar reintentos y pérdida de conectividad en un cliente real.

CI backend verificada: run 48256467405, commit 684c892af169351eeed21cd35eb6b3eb2b307f53; TypeScript strict SUCCESS, 144/144 pruebas SUCCESS, 9 migraciones y 35 tablas requeridas validadas. Esta validación utiliza SQLite efímero; no representa un despliegue ni una prueba contra D1 remoto.


### 13. Integridad de recuperación de cuentas (solo esquema)

La migración `0010_recovery_lifecycle_integrity.sql` añade historial append-only de estados de recuperación, transiciones permitidas, protección de la espera mínima de 24 horas y versión del verificador HMAC de códigos. Es una modificación de esquema local al repositorio: **no aplicar 0010 a D1 remoto sin autorización expresa**.

La migración no implementa endpoints ni notificaciones. Mantener cualquier futura ruta de recuperación cerrada hasta que el servicio compruebe identidad Discord ya vinculada/código TTR, aplique la espera con reloj del servidor, suspenda el dispositivo perdido y revoque sesiones/leases de forma atómica, y pase pruebas de cancelación/finalización concurrentes. Los 10 códigos de recuperación se mostrarán una sola vez y nunca se registrarán en claro.


### 14. Servicios iniciales de recuperación (internos, no públicos)

En \`login-acceso\` la recuperación cuenta ahora con los siguientes componentes, cubiertos por CI:

- \`src/security/recovery-code-service.ts\`: genera diez códigos con 128 bits aleatorios, almacena únicamente HMAC-SHA-256 con versión de clave, permite consumo único y la regeneración invalida los códigos anteriores no usados. Añade búsqueda no consumidora para enlazar la verificación con el inicio de recuperación.
- \`src/security/account-recovery-service.ts\`: inicia la recuperación para una cuenta y dispositivo activos. Cuando se presenta un código, su consumo se incluye en el mismo lote D1 que crea la recuperación; el código no se consume si el dispositivo no pertenece a la cuenta o ya existe una recuperación activa. Fija la espera mínima de 24 horas, restringe el dispositivo perdido y revoca sus claves, sesiones y leases. El riesgo HIGH requiere revisión manual; CRITICAL queda congelado.
- \`src/security/account-recovery-routes.ts\`: añade \`POST /v1/account-recovery/start\`, limitado por IP y cerrado por defecto. La identidad de la cuenta se deriva del código válido, nunca del cuerpo HTTP. El cliente no puede seleccionar riesgo ni motivo: el flujo de código se fija en HIGH / \`RECOVERY_CODE_VERIFIED\`, con revisión manual y espera de 24 horas. El cuerpo y la respuesta no registran ni devuelven el código.

**Configuración pendiente (no cargada):** \`RECOVERY_CODE_HMAC_CURRENT_VERSION\` y Worker Secrets \`RECOVERY_CODE_HMAC_KEY_V1\`…\`V4\` (32 bytes aleatorios codificados Base64URL), además de \`ACCOUNT_RECOVERY_ENDPOINT_ENABLED=true\` solo durante una ventana de habilitación Staging autorizada. Las claves antiguas deben conservarse mientras existan códigos emitidos con su versión. La ruta exige además el \`DEVICE_RATE_LIMIT_PEPPER\` existente. No poner valores reales en Git, archivos de ejemplo ni CI.

La ruta está integrada en el Worker pero **permanece cerrada** hasta que el flag y la configuración estén presentes. Aún no existe endpoint seguro para emitir/regenerar códigos, consultar o cancelar recuperaciones; la cancelación interna sigue requiriendo identidad reautenticada. No existe entrega real de notificaciones: \`SECURITY_INBOX\` y outbox son solo colas pendientes.

El registro criptográfico del dispositivo sustituto y la finalización atómica ya están implementados en \`recovery-device-registration-service.ts\` y migración \`0011_recovery_device_finalization.sql\`. Esa operación exige recuperación aprobada y espera vencida, verifica prueba P-256, revoca autoridad anterior y crea el nuevo dispositivo/sesión con auditoría/outbox/notificación dentro del lote D1. Todavía no se expone por HTTP.

CI backend verificada: run 48272686266, commit 6b6004024bbf90ab93ff511de45e27f0a28f2cc1; TypeScript strict, suite automatizada y validación local de migraciones SUCCESS. Las pruebas usan SQLite efímero.

**Pendiente antes de habilitar recuperación:** endpoint de emisión/rotación de códigos protegido por autenticación de dispositivo; integración de reautenticación Discord para cancelación; rutas autenticadas de consulta/cancelación y de desafío/finalización del nuevo dispositivo; entrega real de notificaciones con reintentos idempotentes; pruebas específicas de concurrencia cancelación/finalización y de los límites por cuenta/IP/dispositivo.

No aplicar migraciones 0010/0011 a D1 remoto, no desplegar el Worker ni habilitar endpoints sin autorización expresa.# Preparación segura de Cloudflare y Discord

Este documento registra la preparación de infraestructura. La existencia de recursos en Cloudflare no significa que el backend real esté conectado ni que Discord esté configurado.

## Estado actual

**Actualización de implementación (rama `login-acceso`):** el callback Discord, las rutas nativas, el registro de dispositivo y `POST /v1/membership/lease` están conectados en el código y cubiertos por CI. El lease requiere access token, solicitud ECDSA P-256 firmada por el dispositivo, nonce de un solo uso, membresía vigente en D1 y una clave ES256 registrada y firmada por la raíz offline. Las rutas son Staging-only y no se han desplegado. La emisión de lease seguirá cerrada hasta generar/configurar claves y registrar la clave pública firmada en D1. El refresh continúa cerrado por defecto y exige `SESSION_REFRESH_ENDPOINT_ENABLED=true`.

- Worker Staging creado en Cloudflare: `tik-tok-reader-membership-staging`, disponible en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/`. En este momento sigue ejecutando el ejemplo inicial Hello World del panel.
- D1 Staging creada: `tik-tok-reader-membership-staging`.
- La configuración local del repositorio `wrangler.jsonc` registra el binding D1 `DB` con el ID confirmado de Staging.
- Las migraciones todavía no se han aplicado a la base remota; no crear tablas manualmente desde el panel.
- Durable Objects: arquitectura prevista; clases y bindings aún no implementados.
- Discord OAuth Staging: Client ID, Client Secret, Guild ID y Required Role ID están configurados como variables/secretos del entorno según el inventario de infraestructura; callback configurado en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`. No incluir aquí valores secretos.
- Login nativo, registro inicial de dispositivo y emisión de Membership Lease: servicios/rutas implementados en la rama, pero no desplegados ni habilitados remotamente. CI valida JWS ES256 y la resolución FREE/FULL/GUEST/CUSTOM. No se han generado claves operativas, no existe todavía un registro de clave firmado insertado en D1 remoto y Android aún no verifica/almacena leases.
- Secretos: ninguno debe añadirse al repositorio, APK o historial de Git.

## Recursos Staging confirmados

| Recurso | Valor |
| --- | --- |
| Worker | `tik-tok-reader-membership-staging` |
| Worker URL | `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/` |
| D1 database | `tik-tok-reader-membership-staging` |
| D1 Database ID | `55ee6e21-088d-4e6b-9c7d-0850bd3348a4` |
| D1 binding | `DB` |

El Database ID es un identificador de recurso, no un secreto. Los tokens y claves privadas nunca se registran aquí.

## Orden de preparación

### 1. Mantener Staging separado

- Usar el Worker y D1 anteriores exclusivamente para pruebas.
- No configurar recursos de producción en este archivo.
- No conectar el pipeline LIVE ni almacenar cookies, comentarios, regalos, likes o contenido TTS en este backend.

### 2. Configurar Wrangler

- `wrangler.jsonc` es la configuración concreta de Staging para el backend.
- `wrangler.example.jsonc` permanece como plantilla sin IDs reales.
- Antes de desplegar el código del repositorio, verificar desde el equipo de desarrollo que Wrangler apunta al Worker y D1 de Staging:
  ```sh
  npx wrangler whoami
  npx wrangler d1 list
  npx wrangler deployments list
  ```
- No ejecutar todavía `wrangler deploy` ni aplicar migraciones hasta revisar el destino, el código Worker y las pruebas.

### 3. Migraciones D1

El repositorio contiene actualmente las migraciones `0001_initial.sql` a `0008_membership_lease_integrity.sql`. La CI las valida en una base SQLite efímera, incluidas restricciones, índices y triggers de sesiones, registro de dispositivos, policy versions, signing key registry y emisión de leases. La última CI backend verificada (run `48255196790`, commit `1c65116d2fc6d13806ed747b33eb7e9f7807a65d`) terminó SUCCESS: TypeScript strict, 140/140 pruebas y ocho migraciones/35 tablas requeridas validadas. Incluye generación y verificación de claves de firma, así como inventario y revocación de dispositivos con ECDSA P-256 y SQLite. Esto no significa que estén aplicadas en D1 remoto.

La migración inicial está en `migrations/0001_initial.sql`. Antes de aplicarla remotamente:
1. Revisar el SQL y los cambios esperados.
2. Confirmar que el destino es `tik-tok-reader-membership-staging`.
3. Ejecutar primero una simulación/revisión cuando Wrangler lo permita.
4. Aplicar la migración únicamente a Staging y verificar las tablas resultantes.

No crear tablas manualmente desde el dashboard, porque se perdería la trazabilidad de migraciones.

### 4. Durable Objects

Agregar Durable Objects cuando sus clases, migraciones de namespace y pruebas estén implementadas. No crear bindings vacíos ni inventar IDs.

### 5. Discord Developer Portal y OAuth Staging

1. La configuración de Staging ya utiliza el Client ID, Client Secret, Guild ID y Required Role ID del inventario de infraestructura.
2. Redirect URI configurada: `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`.
3. Mantener Authorization Code + PKCE. El Client Secret nunca se incluye en Android.
4. El callback verifica scopes `identify` y `guilds.members.read`, issuer, state, cookie de navegador, identidad y rol requerido.
5. No cambiar la URI ni los scopes sin actualizar la configuración de Discord y las pruebas de integración.
6. No se requiere un Discord Bot Token para el flujo OAuth implementado actualmente.

### 6. Inventario de configuración

**Valores de configuración (no son contraseñas):**
- `APP_ENV`: `staging` o `production`.
- `SESSION_REFRESH_ENDPOINT_ENABLED`: solo `true` para habilitar explícitamente la ruta de refresh después de aprobar integración y pruebas en Staging; mantener ausente o `false` mientras esté en desarrollo.
- `DISCORD_CLIENT_ID`: Client ID de la aplicación.
- `DISCORD_GUILD_ID`: ID del servidor Discord autorizado.
- `DISCORD_REQUIRED_ROLE_ID`: ID del rol requerido para completar OAuth (no equivale por sí solo a conceder membresía FULL).
- `API_PUBLIC_ORIGIN`: origen HTTPS real del Worker.
- `ANDROID_APP_LINK_HOST`: host HTTPS verificado para App Links.
- `LEASE_SIGNING_KEY_ID`: identificador `kid` de la clave operativa ES256 activa en Staging.
- `LEASE_ROOT_PUBLIC_KEY_JWK`: JWK pública P-256 de la raíz offline; es pública, no es secreto y debe coincidir con la raíz incorporada en Android.

**Secretos que solo existirán en Cloudflare Worker Secrets:**
- `DISCORD_CLIENT_SECRET`: secreto OAuth de la aplicación.
- `LEASE_SIGNING_PRIVATE_KEY_PEM`: clave privada operativa P-256 en formato PKCS#8 PEM para firmar leases. Nunca es la clave privada raíz.
- `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`: clave independiente de 32 bytes (Base64URL) para cifrar respuestas idempotentes de refresh y del registro inicial de dispositivo; no reutilizar secretos OAuth ni claves Lease.
- `DEVICE_RATE_LIMIT_PEPPER`: secreto aleatorio independiente (mínimo 32 bytes) para seudonimizar buckets de rate limit de operaciones de dispositivo y registro por IP; no reutilizar la clave de cifrado de idempotencia.
- `DISCORD_BOT_TOKEN`: solo si finalmente se elige verificación de roles mediante bot. Si no se usa ese método, no se crea.

El código de emisión ya consume `LEASE_SIGNING_PRIVATE_KEY_PEM`, `LEASE_SIGNING_KEY_ID` y `LEASE_ROOT_PUBLIC_KEY_JWK`, pero el endpoint permanece sin disponibilidad operativa hasta que se creen las claves y se registre en D1 la clave pública con root signature válida. `LEASE_ROOT_PUBLIC_KEY_JWK` y `LEASE_SIGNING_KEY_ID` son variables públicas/configuración; solo la clave operativa privada va a Worker Secrets. La clave privada raíz se mantiene offline y nunca se carga en Cloudflare, GitHub Actions o Android.

### 7. Cargar secretos cuando el Worker y el código estén listos

Desde `backend/`, Wrangler permite cargar un secreto con:

```sh
npx wrangler secret put DISCORD_CLIENT_SECRET
npx wrangler secret put LEASE_SIGNING_PRIVATE_KEY_PEM
npx wrangler secret put SESSION_IDEMPOTENCY_ENCRYPTION_KEY
npx wrangler secret put DEVICE_RATE_LIMIT_PEPPER
```

Solo ejecutar el comando del bot si se eligió y configuró la estrategia basada en bot:

```sh
npx wrangler secret put DISCORD_BOT_TOKEN
```

**Advertencia:** `wrangler secret put` crea una nueva versión del Worker y puede desplegarla inmediatamente. Por eso no se ejecuta durante esta fase de preparación. Para desarrollo local, copiar el ejemplo a `.dev.vars`, reemplazar los valores en el equipo local y nunca compartir ni confirmar ese archivo.

### 8. Cadena de confianza de Membership Lease

1. Generar offline una raíz P-256 y conservar su clave privada en almacenamiento frío, fuera de GitHub/Cloudflare.
2. Generar una clave operativa P-256 independiente para Staging; exportar su privada PKCS#8 PEM solo para cargarla como Worker Secret.
3. Firmar con la raíz el registro canónico de la clave pública operativa (environment, kid, ES256, JWK pública, valid_from, valid_until) y cargar la fila en `signing_key_registry` después de aplicar la migración 0008.
4. Configurar `LEASE_ROOT_PUBLIC_KEY_JWK` y `LEASE_SIGNING_KEY_ID` como variables Staging; cargar `LEASE_SIGNING_PRIVATE_KEY_PEM` como Worker Secret solo durante una ventana de despliegue autorizada.
5. La raíz pública debe ser la misma que Android incorpora como trust anchor. No copiar la privada raíz al Worker ni al APK.
6. Rotación: retirar K1 y activar K2 mediante una operación transaccional auditada; no reactivar claves retiradas/revocadas.

No se han generado ni cargado estas claves todavía. No ejecutar comandos `wrangler secret put` en esta fase porque pueden crear una versión/despliegue del Worker.

### 9. Controles antes de cualquier despliegue

- Verificar que el entorno seleccionado sea Staging.
- Revisar los IDs de cuenta, Worker, D1, Durable Objects, Guild y roles.
- Confirmar el dominio HTTPS, Redirect URI y App Links.
- Confirmar que todos los secretos requeridos existen sin imprimir sus valores.
- Ejecutar typecheck, pruebas de política, pruebas de rutas y validación de migraciones.
- Comprobar que `/health` no exponga datos internos y que las rutas protegidas sigan cerradas hasta completar sus controles.
- No tocar el pipeline LIVE ni introducir cookies/eventos TikTok en este backend.

## Lo que nunca debes enviar por chat o guardar en Git

Client Secret, Bot Token, Cloudflare API Token, claves privadas, recovery codes, refresh tokens o archivos reales `.dev.vars`/`.env`. Si alguno se expone accidentalmente, revocarlo/rotarlo desde el proveedor.


La suite `npm test` aplica las ocho migraciones en SQLite en memoria y cubre rotación, idempotencia, rollback, concurrencia, anti-replay, registro atómico de dispositivos y emisión de Membership Lease. No sustituye la prueba contra Cloudflare D1 remoto.


La suite SQLite también ejecuta el handler HTTP de refresh con firma ECDSA P-256 real y valida nonce, rate limit, rotación, retry idempotente y replay. No sustituye la prueba contra Cloudflare D1 remoto ni contra un Worker desplegado.

### 10. Generadores offline de claves ES256

Los scripts `scripts/generate-lease-root.mjs` y `scripts/generate-lease-signing-key.mjs` están cubiertos por la CI. El primero genera la raíz P-256; el segundo crea una clave operativa por entorno, firma su registro público con la raíz y produce el SQL público y el PEM operativo separado. La raíz privada permanece offline. Los artefactos se crean con escritura exclusiva y permisos restringidos, y `secure-output/` está excluido de Git.

La CI corrigió y validó el manejo de `KeyObject` público en el generador operativo: 136/136 pruebas aprobadas en el run 48254345428. **No se han generado claves reales ni cargado secretos.** La generación real debe hacerse localmente en un equipo seguro, después de revisar la ruta de salida y el resguardo de la clave raíz.
### 11. Inventario y revocación de dispositivos

El código incluye `GET /v1/devices` y `POST /v1/devices/{deviceId}/revoke`. Ambos requieren access token válido, firma del dispositivo activo, timestamp y nonce de un solo uso. La revocación afecta dispositivo, claves, sesiones y Membership Leases en una sola operación D1 y crea un registro de auditoría.

Mantener `DEVICE_MANAGEMENT_ENDPOINT_ENABLED` desactivado. Antes de habilitarlo en Staging, completar integración Android, revisar pruebas de extremo a extremo contra el Worker desplegado y verificar que el hostname, `APP_ENV`, D1 y secretos correspondan exclusivamente a Staging. No habilitar el endpoint solo porque CI SQLite haya pasado.

La revocación remota no puede alcanzar inmediatamente un dispositivo desconectado; un lease offline ya emitido puede seguir siendo válido hasta su expiración, con máximo de 24 horas y límites adicionales de sesión/membresía/clave.

### 12. Rotación de claves de dispositivos

Se añadieron las rutas POST /v1/devices/key-rotation/challenge y POST /v1/devices/key-rotation/complete. La primera emite un reto de 256 bits ligado a la cuenta y al dispositivo, con TTL de 120 segundos. La segunda exige la solicitud autenticada por K1 y una prueba de posesión ECDSA P-256 firmada por K2.

La migración 0009_device_key_rotation_atomicity.sql registra la operación y permite completar en un único D1 batch: consumir reto, reemplazar K1, activar K2, actualizar la clave vigente del dispositivo, invalidar Membership Leases vinculados a K1 y registrar auditoría. La respuesta puede recuperarse de forma idempotente mediante el mismo cuerpo, K2 activa y un nonce HTTP nuevo.

**Mantener DEVICE_KEY_ROTATION_ENDPOINT_ENABLED desactivado.** No aplicar la migración 0009 a D1 remoto ni desplegar el Worker sin autorización expresa. Antes de habilitar el flujo, integrar Android Keystore para generar y persistir K2 antes de enviar la solicitud, y verificar reintentos y pérdida de conectividad en un cliente real.

CI backend verificada: run 48256467405, commit 684c892af169351eeed21cd35eb6b3eb2b307f53; TypeScript strict SUCCESS, 144/144 pruebas SUCCESS, 9 migraciones y 35 tablas requeridas validadas. Esta validación utiliza SQLite efímero; no representa un despliegue ni una prueba contra D1 remoto.


### 13. Integridad de recuperación de cuentas (solo esquema)

La migración `0010_recovery_lifecycle_integrity.sql` añade historial append-only de estados de recuperación, transiciones permitidas, protección de la espera mínima de 24 horas y versión del verificador HMAC de códigos. Es una modificación de esquema local al repositorio: **no aplicar 0010 a D1 remoto sin autorización expresa**.

La migración no implementa endpoints ni notificaciones. Mantener cualquier futura ruta de recuperación cerrada hasta que el servicio compruebe identidad Discord ya vinculada/código TTR, aplique la espera con reloj del servidor, suspenda el dispositivo perdido y revoque sesiones/leases de forma atómica, y pase pruebas de cancelación/finalización concurrentes. Los 10 códigos de recuperación se mostrarán una sola vez y nunca se registrarán en claro.


### 14. Servicios iniciales de recuperación (internos, no públicos)

En `login-acceso` existen dos servicios internos, cubiertos por CI:

- `src/security/recovery-code-service.ts`: genera lotes de diez códigos con 128 bits aleatorios, almacena únicamente HMAC-SHA-256 con versión de clave, permite consumo único y la regeneración invalida los códigos anteriores no usados. El servicio recibe un key ring en memoria; **todavía no existe configuración de secretos ni endpoint para emitir códigos reales**.
- `src/security/account-recovery-service.ts`: inicia una recuperación solo con una cuenta activa, dispositivo activo e identidad previamente verificada por el llamador. La operación D1 es atómica: fija la espera mínima de 24 horas, mueve el dispositivo perdido a `PENDING_RECOVERY`, revoca su clave activa, sesiones y leases, y registra auditoría y eventos de notificación pendientes. Riesgo HIGH pasa a revisión manual; CRITICAL queda congelado. Ningún nivel omite la espera mínima. También incluye cancelación interna solo para la cuenta reautenticada; cancelar no reactiva el dispositivo perdido ni sus credenciales.

La notificación está únicamente en cola (`SECURITY_INBOX`/outbox); **no se envía todavía**. Estos módulos no están conectados a rutas públicas ni al callback OAuth. No aceptar identificadores de cuenta ni pruebas de identidad directamente desde Android.

CI backend verificada: run 48268163154, commit 168cb7c1fa6678f4ecd3f3d7daa43dccfde88914; TypeScript strict SUCCESS, 158/158 pruebas SUCCESS y validación local de migraciones. Las pruebas usan SQLite efímero.

**Pendiente antes de habilitar recuperación:** límites de intentos por cuenta/IP/dispositivo; integración del key ring con secretos versionados; rutas autenticadas para iniciar, consultar y cancelar; entrega real de notificaciones; registro del nuevo dispositivo en estado `PENDING_RECOVERY`; finalización atómica después de las 24 horas; pruebas de concurrencia entre cancelación y finalización.

No aplicar migración 0010 a D1 remoto, no desplegar el Worker ni habilitar endpoints sin autorización expresa.

### 15. Emisión y regeneración autenticada de códigos de recuperación

En `login-acceso` se implementó `POST /v1/recovery-codes/issue`. La ruta permanece **cerrada por defecto** y solo acepta el host exacto de Staging con `APP_ENV=staging` y `RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED=true`.

Controles obligatorios de la ruta:

- Firma ECDSA P-256 sobre método, ruta, cuerpo vacío, timestamp, nonce, request ID y device ID; la clave pública se obtiene del registro activo en D1.
- Reserva anti-replay de nonce/request ID antes de ejecutar la operación.
- Access token vigente y no revocado; su sesión debe pertenecer al mismo dispositivo autenticado por firma y haber sido creada en los últimos cinco minutos (reautenticación reciente mediante el flujo de inicio de sesión).
- Rate limit por dispositivo (3/minuto), cuenta (2/minuto) e IP (5/minuto). Los identificadores de buckets se derivan mediante HMAC con `DEVICE_RATE_LIMIT_PEPPER`.
- Key ring HMAC versionado de 32 bytes. D1 conserva únicamente verificadores HMAC; el lote anterior de códigos no usados se invalida atómicamente al regenerar.
- La emisión se bloquea si la cuenta tiene una recuperación activa. La regeneración invalida el lote anterior y no permite dos lotes válidos simultáneos.
- La respuesta contiene exactamente diez códigos y utiliza `Cache-Control: no-store` y `Pragma: no-cache`. El servidor no ofrece una ruta para volver a consultar el texto claro. La aplicación debe mostrarlos una sola vez y pedir al titular que los guarde de forma segura.
- El cuerpo HTTP debe estar vacío. La autenticación usa `Authorization: Bearer` y los encabezados firmados `x-ttr-device-id`, `x-ttr-timestamp`, `x-ttr-nonce`, `x-ttr-request-id` y `x-ttr-signature`.

Nueva configuración de Worker Staging:

- Variable de configuración: `RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED` (mantener ausente o `false`).
- Reutiliza `DEVICE_RATE_LIMIT_PEPPER` y `RECOVERY_CODE_HMAC_CURRENT_VERSION` / `RECOVERY_CODE_HMAC_KEY_V1` a `RECOVERY_CODE_HMAC_KEY_V4` ya descritos arriba.
- No crear claves reales ni cargar secretos durante esta fase. Cada clave HMAC debe ser independiente, aleatoria y de 32 bytes codificada Base64URL. No reutilizar claves OAuth, Lease o cifrado de idempotencia.

La prueba SQLite de la ruta cubre emisión de diez códigos, regeneración e invalidación de los diez anteriores, almacenamiento exclusivo de verificadores, sesión inválida, firma no registrada y cierre por feature flag. Es una prueba local; no equivale a habilitar el endpoint ni probar D1/Worker remoto.

No habilitar el flag, cargar secretos, desplegar el Worker ni aplicar migraciones remotas sin autorización expresa.

### 16. Consulta y cancelación mediante reautenticación Discord

Se añadió la migración `0012_discord_recovery_reauthentication.sql` y el adaptador `src/security/discord-recovery-action.ts`. Permiten consultar el estado de una recuperación y solicitar su cancelación después de una nueva autenticación OAuth de Discord.

Flujo Staging previsto (mantener cerrado):

- Iniciar consulta: `GET /v1/auth/discord/recovery/start?recovery_id=<UUID>&action=status`
- Iniciar cancelación: `GET /v1/auth/discord/recovery/start?recovery_id=<UUID>&action=cancel`
- Obtener desafío para el nuevo dispositivo (solo tras aprobación y vencimiento de las 24 h): `GET /v1/auth/discord/recovery/start?recovery_id=<UUID>&action=challenge`
- Completar el registro con prueba ECDSA P-256 del dispositivo nuevo: `POST /v1/account-recovery/device/complete`.
- Variables de control adicionales: `ACCOUNT_RECOVERY_DISCORD_ENDPOINT_ENABLED` y `ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED` (mantener ambas ausentes o `false`).
- OAuth solicita únicamente el scope `identify` para esta operación. Se conserva Authorization Code + PKCE, state aleatorio, cookie de vinculación HttpOnly/Secure/SameSite=Lax, expiración de 10 minutos, consumo único y rate limit por IP.
- El callback obtiene el ID Discord directamente de `/users/@me` y exige una identidad DISCORD previamente vinculada y no desvinculada a una cuenta activa. No acepta accountId ni subject desde el cliente, no crea cuentas y no depende del rol de servidor para demostrar titularidad de la cuenta.
- La transacción OAuth queda ligada en D1 al recovery ID y a la acción inmutable (`STATUS` o `CANCEL`). El callback devuelve JSON `no-store` con estado, marcas de tiempo y confirmación de que el dispositivo anterior sigue restringido.
- Cancelar crea auditoría, outbox y notificación de seguridad dentro de la misma operación D1. Si ya fue cancelada, la acción se informa de forma idempotente; una recuperación completada u otro estado no cancelable no se revierte.
- La cancelación nunca restaura el dispositivo perdido, sus claves, sesiones ni leases.

Las pruebas SQLite verifican identidad Discord vinculada, identidad incorrecta/desvinculada, consulta de estado, cancelación, restricción permanente del dispositivo perdido e idempotencia de auditoría/notificación. El desafío se emite desde OAuth solo para una recuperación aprobada cuya espera ya venció. El endpoint de finalización valida cuerpo acotado, firma ECDSA de la clave nueva, ventana temporal, rate limits por IP/recuperación y clave de cifrado de idempotencia; activa el nuevo dispositivo, crea sesiones y revoca las autoridades anteriores en un único batch D1. La respuesta de credenciales es `no-store` y la copia idempotente se conserva cifrada por 120 segundos.

La finalización usa `SESSION_IDEMPOTENCY_ENCRYPTION_KEY` (Worker Secret independiente de 32 bytes Base64URL) y `DEVICE_RATE_LIMIT_PEPPER`. Variable adicional: `ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED` (mantener ausente o `false`). No generar ni cargar secretos durante esta fase.

La migración y el código siguen siendo locales a `login-acceso`; no se ha aplicado la migración a D1 remoto, ni desplegado el Worker, ni habilitado las variables.


### 17. Outbox durable de eventos de seguridad (motor interno, proveedor aún no configurado)

Se añadió `0013_security_outbox_delivery.sql` y el motor interno `src/security/security-event-outbox.ts`.

La migración conserva `published_at` por compatibilidad y añade un estado explícito de entrega:

- `PENDING`: listo para un intento cuando venza `next_attempt_at`.
- `PROCESSING`: reclamado por un worker con `lock_token` y lease `locked_until`.
- `DELIVERED`: el adaptador confirmó la operación y se registró `delivered_at` / `published_at`.
- `DEAD_LETTER`: error permanente o máximo de intentos alcanzado.

El motor reclama lotes limitados mediante un único UPDATE condicionado; solo procesa leases vencidos o filas pendientes. Tras un cierre inesperado, otro worker puede recuperar el registro cuando expire el lease. Los intentos fallidos transitorios usan backoff exponencial con jitter y un máximo de seis horas; errores permanentes van a dead-letter. El ID inmutable del evento es la clave de idempotencia que el adaptador debe respetar para evitar duplicados cuando el proveedor haya aceptado un mensaje pero el Worker pierda la confirmación.

La tabla mantiene inmutables el tipo de evento, aggregate ID, digest e instante de creación. No se incorporan cuerpos de mensajes, códigos de recuperación, tokens, comentarios LIVE ni datos de contacto. Los errores persistidos son códigos internos permitidos; no se guarda el texto arbitrario devuelto por un proveedor.

**Límite importante:** esta etapa implementa y prueba el motor durable, no el envío externo. No hay todavía un proveedor privado configurado ni un manejador `scheduled` activo. No se debe habilitar una entrega real ni afirmar que un mensaje salió hasta integrar un adaptador concreto, verificar su destinatario desde datos del servidor y configurar sus credenciales. No se han creado secretos, no se ha desplegado el Worker ni se ha aplicado la migración a D1 remoto.

Pruebas locales añadidas: confirmación de entrega, clave de idempotencia estable, retry transitorio y backoff, recuperación de lease expirado, dead-letter por error permanente, exclusión mutua de workers concurrentes e inmutabilidad del payload/estado terminal. La CI compila el servicio y ejecuta estas pruebas junto con el conjunto completo.


### 18. Bandeja privada de notificaciones de seguridad (Staging, cerrada por defecto)

Se añadió la migración `0014_security_notification_inbox.sql`, el servicio `src/security/security-notification-inbox-service.ts` y la ruta `src/security/security-notification-inbox-route.ts`.

Endpoints previstos (mantener deshabilitados):

- `GET /v1/security/notifications`: devuelve hasta 50 notificaciones de recuperación pertenecientes exclusivamente a la cuenta autenticada y el contador de no leídas.
- `POST /v1/security/notifications/<UUID>/read` con cuerpo exacto `{}`: marca como leída una notificación propia. La operación es idempotente; no permite marcar registros de otra cuenta ni revertir el marcador.

La ruta exige simultáneamente `APP_ENV=staging`, host exacto de Staging, `SECURITY_NOTIFICATION_INBOX_ENDPOINT_ENABLED=true`, `DEVICE_RATE_LIMIT_PEPPER`, firma ECDSA P-256 de un dispositivo activo, nonce/request ID anti-replay, límite por dispositivo y access token vigente de la misma sesión/dispositivo. El account ID se deriva exclusivamente de la sesión verificada; nunca del cuerpo, query string ni encabezados del cliente.

La respuesta es `no-store` y solo expone tipo fijo, estado de entrega, fechas y marcador de lectura. No devuelve datos del proveedor, códigos de recuperación, tokens, payloads LIVE ni cuerpos arbitrarios. El cliente debe traducir `notificationType` mediante textos locales conocidos; no interpretar contenido del servidor como HTML.

La variable `SECURITY_NOTIFICATION_INBOX_ENDPOINT_ENABLED` debe permanecer ausente o `false` hasta la integración y pruebas de Android. El marcador `read_at` es independiente del estado de entrega externa: que una notificación aparezca en la bandeja **no significa** que se haya enviado un mensaje por Discord o correo. No se ha desplegado el Worker ni aplicado las migraciones 0013/0014 a D1 remoto.


### 19. Consentimiento revocable para avisos privados de Discord

La migración `0015_security_notification_consent.sql` y el servicio interno `src/security/security-notification-preferences.ts` añaden consentimiento explícito para futuros mensajes privados de seguridad por Discord.

- La ausencia de una preferencia equivale a **no autorizado**.
- `discord_dm_enabled` solo puede activarse con consentimiento versión 1 y una marca temporal de aceptación.
- La revocación desactiva el canal inmediatamente, conserva la fecha/version de aceptación para auditoría y registra el evento de revocación.
- Cada alta y baja se escribe junto con su evento `audit_events` en un único batch D1.
- El servicio solo acepta un account ID que el llamador debe obtener de una sesión verificada; no envía mensajes ni acepta destinatarios Discord del cliente.
- La migración no activa proveedores, no programa entregas y no requiere secretos.

**Estado:** el consentimiento permanece desactivado por defecto y no hay todavía envío externo. Antes de crear el adaptador Discord DM se debe resolver el destinatario desde la identidad Discord activa vinculada a la cuenta, exigir este consentimiento vigente, definir la política de idempotencia del proveedor y probar los casos de identidad desvinculada, cuenta suspendida, revocación y reintentos. No desplegar ni aplicar la migración 0015 a D1 remoto sin autorización expresa.


### 20. Adaptador de mensajes privados Discord (sin habilitar)

Se añadió `src/security/discord-dm-notification-provider.ts` y sus pruebas. El adaptador:
- Solo admite eventos de recuperación conocidos y textos fijos escritos en el servidor. No transmite payloads, digest, códigos de recuperación, tokens, datos LIVE ni contenido aportado por clientes.
- Resuelve `account_id` desde el agregado de recuperación y vuelve a consultar cuenta activa, identidad Discord verificada/vinculada y consentimiento vigente.
- Comprueba el consentimiento una segunda vez después de abrir el canal DM y justo antes de enviar el mensaje.
- Usa `allowed_mentions: { parse: [] }`, nonce determinista de 25 caracteres y `enforce_nonce: true`.
- Clasifica errores sin guardar respuestas arbitrarias del proveedor. En HTTP 429 respeta `retry_after` y el motor Outbox programa el siguiente intento con ese tiempo acotado.
- Requiere la variable `SECURITY_DISCORD_DM_DELIVERY_ENABLED=true` y el secreto independiente `DISCORD_BOT_TOKEN`. Ambos son necesarios; si falta cualquiera, no se realiza ninguna llamada a Discord.

**Límite de idempotencia:** Discord documenta que `enforce_nonce` verifica la unicidad solo durante los últimos minutos. Por tanto, evita duplicados en la ventana reciente, pero no garantiza exactamente una entrega ante una respuesta perdida y una repetición mucho más tarde. El Outbox conserva semántica de entrega al menos una vez; no se debe prometer exactamente una vez.

**Estado actual:** el adaptador y las pruebas están en código, pero no se ha conectado a un manejador `scheduled`, no se ha activado el flag, no se ha creado/cargado `DISCORD_BOT_TOKEN`, no se ha desplegado el Worker y no se ha aplicado ninguna migración remota. La entrega real continúa deshabilitada. Antes de habilitarla falta completar la política de deduplicación de largo plazo, revisar permisos/intents y política de DMs del bot, probar contra un entorno Discord controlado y autorizar por separado la configuración/despliegue.

La suite mock incluye ahora opt-out, revocación entre la apertura del DM y el envío, respuestas 403/5xx, timeout, 429 con `retry_after`, y reutilización del nonce estable ante reintentos. Estas pruebas no contactan Discord ni requieren un token real.


### 21. Idempotencia duradera y resultado ambiguo de Discord

La migración `0016_security_notification_delivery_ledger.sql` añade `security_notification_delivery_attempts`, una bitácora independiente del Outbox con nonce estable, canal, identificador del mensaje y estados terminales.

Política deliberada:
- `PREPARED`: todavía no se ha iniciado el POST irreversible; es seguro reintentar.
- `SENDING`: el POST puede estar en curso. Una segunda ejecución espera y no dispara otro mensaje.
- `SENT`: conserva el ID confirmado; una repetición devuelve la misma referencia sin llamar de nuevo a Discord.
- `UNKNOWN`: el POST pudo haber sido aceptado, pero se perdió la confirmación. No se reenvía automáticamente.
- `SUPPRESSED`: identidad o consentimiento no válidos; no se envía.
- `FAILED`: Discord rechazó definitivamente la operación; no se reenvía.

Si una ejecución desaparece mientras figura como `SENDING`, una ejecución posterior espera 120 segundos y después la convierte en `UNKNOWN`. Esto evita duplicados automáticos a costa de que un aviso pueda quedar sin entregar cuando el proceso se interrumpe justo antes de enviar. **No es entrega exactamente una vez**: sin una clave de idempotencia permanente ofrecida por Discord, no es posible garantizar simultáneamente ausencia de duplicados y entrega eventual después de un resultado ambiguo.

Los 429 antes del POST de mensaje vuelven a `PREPARED` y respetan `retry_after`; los timeouts/5xx durante el POST quedan en `UNKNOWN`. La deduplicación `nonce/enforce_nonce` sigue siendo una protección adicional de ventana corta, no el mecanismo principal.

La bitácora no contiene token del bot, texto de mensajes, recovery codes ni contenido de usuarios. La migración es aditiva y solo se valida en SQLite local por CI; no se ha aplicado a D1 remoto.


### 22. Ciclo programado del Worker (cerrado por defecto)

El Worker ahora exporta un manejador `scheduled` que puede ejecutar el procesador Outbox en lotes de 10, pero exige simultáneamente:
- `APP_ENV=staging`
- `SECURITY_OUTBOX_SCHEDULED_ENABLED=true`
- `SECURITY_DISCORD_DM_DELIVERY_ENABLED=true`
- `DISCORD_BOT_TOKEN` configurado
- binding D1 `DB`

Si falta cualquiera, el manejador retorna sin consultar D1 ni contactar Discord. Se añadieron pruebas para verificar el cierre por defecto y el rechazo de producción incluso con los flags presentes.

**No se añadió ningún cron a `wrangler.jsonc`**. Por tanto, todavía no existe programación activa. La activación futura requiere revisar los permisos del bot, aprobar la política operativa de estados `UNKNOWN`/dead-letter y autorizar por separado la configuración de secretos y el despliegue staging.

### 23. Revisión operativa de entregas ambiguas y dead-letter (sin acciones automáticas)

Los estados UNKNOWN de security_notification_delivery_attempts y DEAD_LETTER de security_event_outbox requieren revisión administrativa; no deben tratarse como errores que puedan reabrirse mediante un reintento ordinario.

Política de seguridad vigente:

- UNKNOWN significa que Discord pudo aceptar el mensaje, pero no existe confirmación durable. **No reenviar el mismo outbox ID**, no cambiar su nonce y no devolver su ledger a PREPARED.
- DEAD_LETTER es terminal. No cambiar directamente su delivery_status a PENDING ni borrar el registro para forzar un nuevo intento.
- Si el operador confirma en Discord que el mensaje existe, la resolución futura debe registrar el ID de mensaje y el actor administrativo como evidencia; no debe reescribir la historia del ledger.
- Si se confirma que no se entregó, se debe cerrar el caso sin reenvío automático. Cualquier nuevo aviso requerirá una acción explícita separada, una nueva identidad de evento/idempotency key y auditoría; nunca reciclar el outbox ID anterior.
- No copiar tokens, cuerpos completos de mensajes, datos de contacto ni información de recuperación a tickets o registros de revisión.

La base inicial define admin_role_assignments (incluidos OWNER y SECURITY_ADMIN) y admin_action_approvals. En la fase original de este diseño aún no había autorización administrativa conectada a la revisión de entregas. **Estado actualizado:** las secciones 24 y 25 implementan y prueban una bandeja de solo lectura autenticada, y la sección 26 incorpora el servicio interno de doble aprobación. La bandeja no acepta actorAccountId del cliente: el actor se deriva de una sesión verificada y su rol activo se comprueba en D1.

La resolución queda registrada como evidencia append-only y nunca modifica los estados terminales UNKNOWN, FAILED, SUPPRESSED o DEAD_LETTER. No se implementa una función de reenvío desde esta bandeja.

**Estado:** la programación del Worker sigue sin cron y desactivada por flags; no hay secretos configurados, despliegue ni migraciones remotas. Esta sección documenta la política y los requisitos pendientes, no habilita operación real.

### 24. Servicio interno de consulta administrativa (solo lectura)

Se añadió src/security/security-notification-delivery-review.ts y su suite SQLite. listSecurityDeliveryReview comprueba en D1 que el actor corresponda a una cuenta ACTIVE con rol OWNER o SECURITY_ADMIN no revocado y limita el resultado a 50 registros. La consulta muestra únicamente ID del evento Outbox, tipo fijo, estado, intentos, fecha y códigos internos de error. No expone aggregate_id, digest, destinatario, contenido, channel_id ni provider_reference.

El servicio se conecta únicamente a la ruta de consulta descrita en la sección 25. El parámetro actorAccountId se deriva del access token y de la sesión verificada por el handler; nunca se copia de query, body o headers. La ruta expone exclusivamente metadatos mínimos y permanece desactivada por defecto.

Pruebas CI: el servicio compila con TypeScript strict y sus pruebas SQLite cubren OWNER/SECURITY_ADMIN, rol revocado, rol SUPPORT, estados UNKNOWN/DEAD_LETTER, límite de resultados y no-mutación. Las pruebas end-to-end de la sección 25 cubren firma de dispositivo, sesión, permiso, denegación y cierre por defecto. Las migraciones remotas y la operación real siguen deshabilitadas.

### 25. Endpoint administrativo de revisión (Staging, cerrado por defecto)

Se añadió `GET /v1/admin/security-delivery-review`, integrado en el Worker y respaldado por el servicio de consulta de OWNER/SECURITY_ADMIN. La ruta exige simultáneamente el host exacto de Staging, `APP_ENV=staging`, `SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED=true`, `DEVICE_RATE_LIMIT_PEPPER`, firma ECDSA P-256 de un dispositivo activo, nonce/request ID anti-replay, límite de frecuencia y access token vigente de la misma sesión/dispositivo. El actor se deriva exclusivamente de la sesión autenticada. No se aceptan account IDs, roles ni filtros del cliente.

El endpoint permanece cerrado si falta cualquier condición y responde como ruta inexistente. No se añadió cron ni se habilitó el proveedor Discord. La ruta no cambia estados ni ejecuta reenvíos.

Las pruebas end-to-end verifican acceso con OWNER, denegación a SUPPORT con auditoría, rechazo de firma inválida y respuesta 404 cuando el flag o el host no coinciden.

Cada consulta autorizada o denegada por falta de rol queda registrada en `security_admin_delivery_review_audit`. Esta tabla no tiene FK hacia cuentas para que la eliminación de una cuenta no altere la evidencia; sus triggers impiden UPDATE y DELETE. Se limita la respuesta a metadatos operativos mínimos y nunca devuelve contenido de mensajes, destinatarios, nonce, canal, provider reference ni payload.

La nueva migración `0017_audit_events_append_only.sql` crea la tabla y los guards; el nombre del archivo es histórico, no modifica la tabla general `audit_events`. La validación local comprueba inserción, inmutabilidad y rechazo de borrado. Mantener `SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED` ausente o `false` hasta terminar integración y pruebas controladas.

No existe todavía ninguna operación de resolución/cierre de casos ni una aprobación de dos administradores conectada al flujo. Esa será una fase separada; no se permitirá que una consulta de solo lectura se convierta en una acción de reenvío.

### 26. Resolución administrativa con doble control (servicio interno, sin endpoint)

Se añadió la migración `0018_security_delivery_two_person_review.sql` y el servicio `src/security/security-delivery-review-workflow.ts`. Permiten proponer dos desenlaces para un caso `UNKNOWN`/ `DEAD_LETTER`: `CONFIRMED_SENT` (requiere un ID de mensaje Discord válido) o `CLOSED_UNDELIVERED` (sin ID de mensaje).

Controles:
- Solo una cuenta activa con rol vigente `OWNER` o `SECURITY_ADMIN` puede crear una propuesta.
- La propuesta contiene un digest SHA-256 de todos los campos inmutables y caduca en 15 minutos.
- Solo existe una propuesta pendiente por evento Outbox.
- La misma cuenta no puede solicitar y aprobar. La aprobación requiere una segunda cuenta activa con rol `OWNER` o `SECURITY_ADMIN`.
- La decisión y el registro de resolución se escriben en un único D1 batch; una carrera entre aprobadores solo puede producir una resolución.
- La propuesta pasa a estado terminal y la resolución queda append-only, con ambos actores y las marcas de tiempo.
- Ni la aprobación ni el cierre modifican `security_event_outbox` o `security_notification_delivery_attempts`; no se cambia nonce, no se restablece `PREPARED` y no se envía ningún mensaje.

**Estado:** el servicio aún no está conectado a rutas HTTP ni a una consola. No se permite que la app cliente lo invoque directamente. Antes de crear endpoints se completarán las pruebas SQLite/CI y una revisión de la autorización de dos personas, expiración, concurrencia, integridad del digest y estados inmutables. No habilitar el endpoint de consulta ni el Worker programado durante esta etapa.

