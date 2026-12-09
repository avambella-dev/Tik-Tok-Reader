# Preparación segura de Cloudflare y Discord

Este documento registra la preparación de infraestructura. La existencia de recursos en Cloudflare no significa que el backend real esté conectado ni que Discord esté configurado.

## Estado actual

**Actualización de implementación (rama `login-acceso`):** el callback Discord, las rutas nativas `POST /v1/auth/native/start|status|finalize|cancel` y las rutas `POST /v1/devices/register/challenge|complete` están conectados en el código y cubiertos por CI. El registro verifica proof-of-possession ECDSA P-256, consume bootstrap/challenge y crea device + primera sesión dentro de un único D1 batch. Estas rutas solo responden en el hostname exacto Staging con `APP_ENV=staging` y los secretos/bindings requeridos. El refresh continúa cerrado por defecto y exige `SESSION_REFRESH_ENDPOINT_ENABLED=true`. Ninguna de estas versiones de código se ha desplegado.

- Worker Staging creado en Cloudflare: `tik-tok-reader-membership-staging`, disponible en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/`. En este momento sigue ejecutando el ejemplo inicial Hello World del panel.
- D1 Staging creada: `tik-tok-reader-membership-staging`.
- La configuración local del repositorio `wrangler.jsonc` registra el binding D1 `DB` con el ID confirmado de Staging.
- Las migraciones todavía no se han aplicado a la base remota; no crear tablas manualmente desde el panel.
- Durable Objects: arquitectura prevista; clases y bindings aún no implementados.
- Discord OAuth Staging: Client ID, Client Secret, Guild ID y Required Role ID están configurados como variables/secretos del entorno según el inventario de infraestructura; callback configurado en `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`. No incluir aquí valores secretos.
- Login nativo y registro inicial de dispositivo: endpoints de inicio/polling/finalización/cancelación y challenge/complete están implementados en la rama, pero no desplegados. No se ha integrado todavía el cliente Android Keystore ni se emite Membership Lease.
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

El repositorio contiene actualmente las migraciones `0001_initial.sql` a `0007_device_registration_atomicity.sql`. La CI las valida en una base SQLite efímera, incluidas sus restricciones, índices, triggers y tablas de login nativo/registro de dispositivos. La CI backend que validó el servicio y las rutas de registro (run `48251405617`, commit `75e4e7c3289484eef2fc8a76148da3da4248c4bd`) terminó SUCCESS: TypeScript strict, 123/123 pruebas y siete migraciones/35 tablas requeridas validadas. Esto no significa que estén aplicadas en D1 remoto. Un commit posterior solo ajustó el comentario del módulo de cifrado; no cambió la lógica ejecutable.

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

**Secretos que solo existirán en Cloudflare Worker Secrets:**
- `DISCORD_CLIENT_SECRET`: secreto OAuth de la aplicación.
- `LEASE_SIGNING_PRIVATE_KEY_PEM`: clave privada del backend para firmar leases.
- `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`: clave independiente de 32 bytes (Base64URL) para cifrar respuestas idempotentes de refresh y del registro inicial de dispositivo; no reutilizar secretos OAuth ni claves Lease.
- `DEVICE_RATE_LIMIT_PEPPER`: secreto aleatorio independiente (mínimo 32 bytes) para seudonimizar buckets de rate limit de operaciones de dispositivo y registro por IP; no reutilizar la clave de cifrado de idempotencia.
- `DISCORD_BOT_TOKEN`: solo si finalmente se elige verificación de roles mediante bot. Si no se usa ese método, no se crea.

Los nombres son un inventario previsto, no una orden para cargar secretos ahora. No declarar secretos como requeridos hasta que el código que los consume esté implementado y probado.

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

### 8. Controles antes de cualquier despliegue

- Verificar que el entorno seleccionado sea Staging.
- Revisar los IDs de cuenta, Worker, D1, Durable Objects, Guild y roles.
- Confirmar el dominio HTTPS, Redirect URI y App Links.
- Confirmar que todos los secretos requeridos existen sin imprimir sus valores.
- Ejecutar typecheck, pruebas de política, pruebas de rutas y validación de migraciones.
- Comprobar que `/health` no exponga datos internos y que las rutas protegidas sigan cerradas hasta completar sus controles.
- No tocar el pipeline LIVE ni introducir cookies/eventos TikTok en este backend.

## Lo que nunca debes enviar por chat o guardar en Git

Client Secret, Bot Token, Cloudflare API Token, claves privadas, recovery codes, refresh tokens o archivos reales `.dev.vars`/`.env`. Si alguno se expone accidentalmente, revocarlo/rotarlo desde el proveedor.


La suite `npm test` incluye `refresh-rotation-sqlite.test.cjs`: aplica las cinco migraciones en SQLite en memoria y prueba rotación, idempotencia, rollback, concurrencia y anti-replay. No sustituye la prueba contra Cloudflare D1 remoto.


La suite SQLite también ejecuta el handler HTTP de refresh con firma ECDSA P-256 real y valida nonce, rate limit, rotación, retry idempotente y replay. No sustituye la prueba contra Cloudflare D1 remoto ni contra un Worker desplegado.
