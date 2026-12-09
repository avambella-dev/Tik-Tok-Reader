# Membership API contract

## Estado actual

La única ruta habilitada es:

- `GET /health`: comprobación técnica sin datos de usuario ni credenciales.

Todas las rutas `/v1/*` responden `501 NOT_IMPLEMENTED` hasta que sus controles de seguridad estén implementados. No se simula OAuth ni se aceptan planes o permisos enviados por el cliente.

## Reglas obligatorias antes de habilitar rutas de negocio

1. Validación de método, content-type, tamaño y esquema de cada entrada.
2. Autenticación de usuario y vínculo de dispositivo.
3. Firma de solicitud con clave no exportable registrada en Android Keystore para operaciones sensibles.
4. Nonce de un solo uso, timestamp y protección contra replay.
5. Autorización server-side desde la fuente de membresía.
6. Rate limit por cuenta, dispositivo, IP y tipo de operación según riesgo.
7. Idempotency key en mutaciones y eventos externos.
8. Auditoría sin tokens, secretos, cookies ni datos LIVE.
9. Respuestas con códigos estables y sin revelar existencia de cuentas privadas.
10. CORS cerrado a orígenes explícitamente aprobados cuando se habilite el Admin Panel.

## Endpoints previstos (no implementados)

- OAuth: inicio y callback Discord con PKCE/state.
- Cuenta: perfil TTR y preferencias de visibilidad.
- Dispositivos: alta, listado y revocación.
- Membresía: estado y lease firmado.
- Invitaciones: crear, consultar, aceptar, rechazar y cancelar.
- Recuperación: uso y regeneración de códigos.
- Administración: superficie separada, MFA y autorización por rol.

Ninguna de estas rutas debe habilitarse parcialmente ni confiar en un plan enviado por Android.
