# Membership API contract

## Estado y límites

Este contrato describe el código de la rama `login-acceso`. El Worker de Staging no se ha desplegado con estos cambios y las migraciones nuevas no se han aplicado a D1 remoto. Que una ruta tenga un handler en el repositorio no significa que esté habilitada en infraestructura.

La API no acepta planes, permisos, IDs de Discord ni estados de membresía como autoridad enviados por Android. La autorización se deriva de registros verificados en D1.

## Salud y autenticación

- `GET /health`: comprobación técnica mínima.
- `GET /v1/auth/discord/start`: inicia OAuth Authorization Code + PKCE S256. Acepta opcionalmente un intento nativo creado por el servidor.
- `GET /v1/auth/discord/callback`: consume una transacción de un solo uso, valida state, cookie de navegador, issuer, PKCE y la identidad Discord.
- `/v1/auth/native/*`: inicio, consulta y finalización del handoff nativo protegido por secreto de polling y PKCE.
- `GET /v1/auth/discord/recovery/start`: reautenticación Discord para consultar, cancelar o continuar una recuperación, según la acción y los controles del entorno.

### Reglas de membresía Discord

1. Una identidad Discord verificada puede crear o resolver una cuenta con plan `FREE`; no necesita tener el rol de pago.
2. El servidor consulta el rol requerido mediante la API de Discord. Solo una coincidencia exacta del ID de rol concede `FULL`.
3. Si no se puede demostrar el rol, el acceso concedido en esa sincronización es `FREE`; el cliente no puede solicitar `FULL`.
4. La sincronización actual ocurre durante el inicio de sesión nativo. No existe todavía un reconciliador periódico de roles. La pérdida del rol se refleja en el siguiente inicio de sesión que complete la verificación.
5. Cuando cambia el plan Discord, el servicio actualiza la membresía y revoca en D1 los leases pendientes vinculados a la membresía cuyo tipo anterior ya no corresponde. Un lease firmado que esté almacenado sin conexión puede seguir siendo válido hasta su expiración.
6. Las membresías `GUEST` y otras concesiones no Discord se mantienen separadas de la sincronización FREE/FULL de Discord.

El token OAuth de Discord se utiliza solo en el servidor y se intenta revocar al terminar. No se devuelve ni se persiste en D1. Las transacciones PKCE tienen vencimiento; state y el vínculo de navegador se guardan como hashes.

## Rutas con handlers conectados

Las rutas siguientes tienen adaptadores en el código; cada una conserva sus propias validaciones, autenticación y banderas de habilitación:

- Sesiones: `POST /v1/sessions/refresh`.
- Membresía: `/v1/membership/lease`.
- Dispositivos: `/v1/devices`, `/v1/devices/{deviceId}/revoke`, `/v1/devices/register/*` y `/v1/devices/key-rotation/*`.
- Recuperación: `/v1/account-recovery/*`, `/v1/account-recovery/device/complete` y `/v1/recovery-codes/issue`.
- Notificaciones de seguridad: `/v1/security/notifications` y `/v1/security/notifications/{notificationId}/read`.
- Revisión administrativa de entregas: `/v1/admin/security-delivery-review`.
- Invitaciones GUEST (solo Staging y `GUEST_INVITATION_ENDPOINT_ENABLED=true`): `POST /v1/guest/invitations`, `GET /v1/guest/invitations`, `POST /v1/guest/invitations/{invitationId}/accept`, `/reject`, `/cancel`, `GET /v1/guest/relationship` y `DELETE /v1/guest/relationship`.

### Ciclo GUEST

- El anfitrión debe tener una membresía `FULL` activa y autenticarse con sesión Bearer más solicitud firmada por un dispositivo registrado.
- La invitación se dirige al `ttr_id` del invitado y expira en 24 horas. El invitado solo ve invitaciones dirigidas a su propio `ttr_id`; la aceptación se realiza desde su propia cuenta autenticada.
- La API no acepta `accountId`, `plan` ni permisos del cliente como autoridad. El servidor obtiene la cuenta anfitriona/invitada de la sesión verificada.
- Solo se permite una invitación pendiente y una relación GUEST activa por anfitrión. GUEST conserva permisos FULL excepto `invitations.manage`.
- Si existe un invitado actual, permanece activo hasta que el nuevo invitado acepte. La aceptación sustituye al anterior en una transacción D1; los triggers revocan sus leases y membresía.
- El contador de reemplazos se vincula al periodo FULL del proveedor y limita a cuatro reemplazos. Retirar al invitado no reinicia el contador: una nueva invitación dentro del mismo periodo sigue contando como reemplazo.
- La baja verificada del anfitrión FULL revoca automáticamente la relación GUEST, la membresía y los leases derivados.

Los handlers están sujetos a `APP_ENV=staging`, controles de endpoint y secretos configurados según cada módulo. El refresh, los leases y las rutas de recuperación no deben considerarse operativos hasta completar configuración, despliegue y pruebas contra D1 real.

Las rutas `/v1/*` sin handler explícito siguen respondiendo `501 NOT_IMPLEMENTED`; las rutas desconocidas responden `404`.

## Funciones aún pendientes

- Reconciliación periódica de roles Discord y revocación sin esperar al siguiente inicio de sesión.
- Integración Android para verificar, almacenar, renovar y aplicar Membership Leases.
- Activación y validación integral del backend contra Cloudflare D1/Worker de Staging.

## Controles obligatorios

1. Validación de método, content-type, tamaño y esquema de cada entrada.
2. Autenticación de cuenta y vínculo criptográfico de dispositivo para operaciones sensibles.
3. Firma ECDSA P-256, timestamp y nonce de un solo uso cuando el endpoint lo requiere.
4. Autorización server-side a partir de la fuente de membresía.
5. Rate limit por IP, dispositivo, cuenta y operación según el riesgo.
6. Idempotencia en mutaciones y eventos externos.
7. Auditoría sin tokens, secretos, cookies, códigos de recuperación ni datos LIVE.
8. No habilitar ni desplegar rutas parcialmente configuradas.
