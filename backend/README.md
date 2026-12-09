# Membership backend

Este directorio contiene la futura API aislada de identidad, membresías y seguridad de Tik Tok Reader. No controla el motor LIVE ni recibe eventos, comentarios, regalos, likes o cookies de TikTok.

## Estado

- Diseño documentado en `docs/TIK_TOK_READER_SECURITY_ARCHITECTURE.md`.
- Esquema inicial D1 en `migrations/0001_initial.sql`.
- Preparación de infraestructura y secretos: `SECURE_SETUP.md`.
- Plantilla no desplegable directamente: `wrangler.example.jsonc`.
- No desplegar todavía: faltan IDs reales de Discord, dominio HTTPS, bindings de Cloudflare y secretos.
- No usar valores de ejemplo como credenciales de producción.

## Límites de seguridad

- El cliente Android es no confiable; la autorización se decide en el backend.
- Los secretos de Discord/Ko-fi y las claves privadas de firma viven únicamente en Cloudflare Secrets.
- Guardar hashes de refresh tokens y códigos de recuperación, nunca sus valores en claro.
- Los endpoints de membresía deben ser idempotentes y validar proveedor, dispositivo y permisos.
- No agregar dependencias ni endpoints de escritura hasta implementar autenticación, autorización, límites y auditoría conjuntamente.
- Una falla del backend de membresías no debe detener TikTok LIVE, comentarios, regalos, likes ni TTS local.

## Próximos pasos técnicos

1. Confirmar cuentas y crear recursos separados de Staging.
2. Crear Worker API y Durable Objects para nonces y operaciones atómicas.
3. Configurar D1 en Staging y aplicar migraciones.
4. Implementar OAuth Discord Authorization Code + PKCE y App Links verificados.
5. Implementar registro de dispositivos y sesiones rotatorias.
6. Implementar MembershipProvider, lease firmado e invitaciones.
7. Añadir Admin API en una superficie separada.

## Validación continua

El workflow `.github/workflows/membership-backend.yml` ejecuta TypeScript estricto, pruebas automatizadas y validación de invariantes de las migraciones. Esta validación no despliega el Worker ni crea recursos de Cloudflare.


### Migración 0010 — integridad de recuperación

`migrations/0010_recovery_lifecycle_integrity.sql` endurece las transiciones de `account_recoveries`, agrega historial append-only de eventos y versiona el verificador HMAC de los códigos. Es únicamente esquema; no habilita el flujo de recuperación. Aplicación remota a D1 y despliegue siguen bloqueados hasta autorización explícita.
