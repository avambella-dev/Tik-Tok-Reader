# Tik Tok Reader — Arquitectura de seguridad, identidad, membresías y administración

> **Estado:** diseño técnico consolidado. Este documento describe la arquitectura aprobada y distingue expresamente lo diseñado de lo que ya está implementado.
> **Fecha de consolidación:** 2026-12-08.
> **Repositorio:** `avambella-dev/Tik-Tok-Reader`.
> **Rama de trabajo:** `login-acceso`.
> **Documento maestro:** `docs/TIK_TOK_READER_SECURITY_ARCHITECTURE.md`.
> **Entornos:** Staging y Producción estrictamente separados.
> **Alcance:** identidad TTR, autenticación, dispositivos, sesiones, membresías, invitados, API, seguridad, recuperación, administración, privacidad, continuidad, actualizaciones y respuesta a emergencias.

---

## 0. Cómo interpretar este documento

Este documento consolida las decisiones de arquitectura acordadas. No es una declaración de que todas las funciones estén construidas, desplegadas o auditadas.

Se utilizarán estas etiquetas:

- **Diseño aprobado:** comportamiento y controles acordados que deberán implementarse.
- **Implementado:** existe código o configuración comprobable en la rama indicada.
- **Pendiente:** falta código, migración, configuración, integración o validación.
- **Objetivo inicial:** valor operativo propuesto que deberá verificarse contra límites, costos y capacidades reales del proveedor.

No se deben inferir capacidades implementadas a partir de la existencia de una tabla, endpoint, variable o sección de documentación.

### Restricciones de trabajo

1. El desarrollo del backend de membresías continúa exclusivamente en `login-acceso` durante esta fase.
2. No modificar `main` ni desplegar Producción como parte de este trabajo.
3. No alterar Android ni el motor LIVE durante el diseño y desarrollo aislado del backend.
4. Ninguna migración D1 o despliegue del Worker se ejecuta sin autorización explícita para esa operación y entorno.
5. Los secretos nunca se solicitan al usuario, se imprimen, se incluyen en el repositorio o se copian a documentación.
6. Las auditorías integrales y pruebas con personas se reservan para el final, después de integrar todos los módulos. Durante el desarrollo se harán comprobaciones técnicas mínimas por componente.
7. Cuando el diseño y el documento estén cerrados, la implementación seguirá la secuencia indicada aquí. Los cambios de Android se integrarán posteriormente sin alterar el comportamiento LIVE.

---

## 1. Principios de seguridad e invariantes

1. El backend es la autoridad de identidad TTR, membresías, permisos, sesiones y dispositivos.
2. Android es un cliente no confiable desde el punto de vista de autorización. Alterar la interfaz, APK, almacenamiento o plan local nunca concede privilegios.
3. La capa de identidad/membresías está aislada del motor TikTok LIVE.
4. Una caída de Worker, D1, Discord, DNS, GitHub o del servicio de claves no debe desconectar automáticamente LIVE ni detener comentarios, TTS/Piper, regalos, likes, estadísticas o las colas locales.
5. FREE conserva las funciones gratuitas y el uso local de LIVE según la política del producto.
6. Las funciones FULL/GUEST protegidas requieren autorización backend y, cuando corresponda, un Membership Lease vigente.
7. No se realiza una llamada remota por cada comentario, regalo, like o evento LIVE.
8. Cada operación protegida se valida en el servidor; una respuesta local o caché no puede elevar permisos.
9. Los permisos desconocidos, expirados, no verificables o revocados se deniegan por defecto.
10. ADMIN es una autorización independiente de FREE, FULL y GUEST. Una membresía nunca concede privilegios administrativos.
11. No almacenar contraseñas Discord, tokens OAuth de Discord, cookies TikTok, tokens de sesión TikTok, comentarios LIVE ni claves privadas Android en el backend.
12. Los secretos de Staging y Producción, así como sus claves criptográficas, son independientes.
13. Las revocaciones no se revierten al restaurar una copia antigua.
14. Las operaciones sensibles deben ser autenticadas, autorizadas, resistentes a repetición, idempotentes cuando corresponda y auditables.
15. No existe protección absoluta contra ingeniería inversa; el objetivo es que las decisiones de autorización y los activos críticos permanezcan bajo control del servidor.

---

## 2. Arquitectura lógica y límites de confianza

### 2.1 Componentes

- **Tik Tok Reader Android:** interfaz, autenticación, claves de instalación protegidas por Android Keystore, almacenamiento seguro de credenciales, verificación de leases y ejecución local de LIVE.
- **Membership API (Cloudflare Workers):** API pública; verifica identidad, sesiones, firmas, permisos, membresías, dispositivos y políticas.
- **D1:** fuente de verdad persistente para cuentas, identidades, membresías, permisos, dispositivos, sesiones, invitaciones, recuperaciones, administración y auditoría.
- **Durable Objects (DO):** coordinación consistente cuando una operación concurrente necesite exclusión mutua, límites compartidos o estado temporal coordinado. No son obligatorios para cada petición.
- **Servicio de firma:** emite leases y registros de claves autorizadas. Las claves privadas operativas se protegen como secretos del Worker; la raíz privada permanece fuera del Worker y del repositorio.
- **Discord OAuth/API:** proveedor externo de identidad y evidencia de pertenencia/rol. Discord no administra directamente los permisos internos TTR.
- **GitHub Actions:** CI, validación de código y migraciones, builds y despliegues controlados por entorno.
- **GitHub Releases:** distribución de artefactos firmados y manifiestos autenticados.
- **Team Control Center:** panel web administrativo separado de Android y de la API pública.
- **Almacenamiento de backups independiente:** copias cifradas, manifiestos de integridad y registro de seguridad que permita reconciliar revocaciones.

### 2.2 Autoridad por componente

| Componente | Autoridad y responsabilidad | No debe hacer |
|---|---|---|
| Android | UI, identidad criptográfica de instalación, credenciales protegidas, verificación de firma y ejecución local | Concederse FULL, modificar membresías o firmar como servidor |
| Worker | Validar solicitudes, autenticación, autorización, reglas y coordinación de servicios | Confiar en el plan enviado por el cliente |
| D1 | Fuente persistente de verdad y restricciones relacionales | Ser sustituida por cachés locales |
| Durable Objects | Coordinar concurrencia y estado temporal cuando se necesite | Ser la única copia de datos críticos |
| Discord | Verificar identidad externa y datos de proveedor permitidos | Emitir permisos TTR directamente |
| Servicio de firma | Firmar leases y registros de claves autorizadas | Compartir claves privadas entre entornos |
| GitHub Actions | Validar y desplegar con privilegios mínimos | Desplegar Producción sin sus aprobaciones |
| Team Control Center | Operaciones administrativas según RBAC y MFA | Compartir privilegios de cliente o saltarse auditoría |

### 2.3 Flujo de autorización

Una solicitud protegida sigue esta secuencia lógica:

1. TLS y validación de origen/endpoint.
2. Sesión TTR válida y no revocada.
3. Cuenta activa y no suspendida.
4. Dispositivo activo y vinculado a la cuenta.
5. Firma criptográfica válida de la solicitud.
6. Timestamp dentro de la ventana admitida.
7. Nonce nuevo y de un solo uso.
8. Request ID e idempotencia cuando aplique.
9. Política de seguridad y estado de incidente.
10. Permiso específico y membresía vigente.
11. Ejecución transaccional y auditoría.

Un fallo en una comprobación necesaria deniega la operación. Los errores no deben revelar datos privados ni permitir enumerar cuentas.

---

## 3. Identidad TTR y cuentas

- Cada cuenta recibe un **Tik Tok Reader ID (TTR ID)** único, permanente y generado por el backend.
- El TTR ID no es contraseña, token ni mecanismo de autenticación.
- La identidad externa Discord se vincula mediante el identificador estable del proveedor.
- El Discord User ID no se expone en búsquedas públicas.
- Cada cuenta tiene un alias público independiente del nombre de Discord.
- La búsqueda por TTR ID es opt-in.
- Para un ID inexistente o no visible, la respuesta no revela cuál condición se cumple.
- Los resultados de búsqueda muestran únicamente los datos públicos autorizados.
- Los límites adaptativos y la auditoría protegen la búsqueda contra enumeración y abuso.
- No se permite cambiar automáticamente la identidad Discord al recuperar una cuenta TTR.

Estados de cuenta previstos:

- `ACTIVE`
- `PENDING_DELETION`
- `SECURITY_REVIEW`
- `SUSPENDED`
- `DELETED`

Las transiciones se realizan en backend, con actor, motivo, timestamp y auditoría.

---

## 4. Planes, membresías y permisos

### 4.1 Tipos de membresía

- **FREE:** funciones gratuitas y capacidades locales permitidas.
- **FULL:** capacidades incluidas en la membresía completa vigente.
- **GUEST:** capacidades permitidas por una relación de invitación vigente con un principal FULL.
- **CUSTOM:** extensibilidad futura para permisos explícitos.
- **ADMIN:** rol administrativo independiente; nunca es un plan de membresía.

El backend determina el plan y los permisos. Android no puede autoconcederse capacidades.

### 4.2 Permisos granulares

- Cada capacidad tiene una clave de permiso estable.
- El backend evalúa permisos individuales, no solo el nombre del plan.
- Un permiso desconocido se deniega por defecto.
- Cambios de membresía o política incrementan `policy_version`.
- Los leases y configuraciones de versiones anteriores dejan de autorizar capacidades revocadas.
- Las funciones gratuitas no dependen de una respuesta positiva del backend para continuar funcionando localmente.
- Las excepciones administrativas para membresías solo pueden realizarlas los roles expresamente autorizados, con doble aprobación cuando corresponda y auditoría inmutable.

### 4.3 Fuentes de membresía

Discord será el proveedor inicial de identidad y la evidencia inicial de elegibilidad según los roles configurados. La decisión final de acceso se representa en el modelo interno TTR y la toma el backend. La integración de proveedores se desacopla mediante una interfaz interna para permitir otros proveedores futuros sin cambiar TTR ID, sesiones, dispositivos o relaciones GUEST.

---

## 5. Discord OAuth e identidad externa

### 5.1 Flujo

- OAuth 2.0 Authorization Code + PKCE S256.
- `state` aleatorio, de un solo uso y ligado a la transacción del navegador.
- Redirect URI exacta y allowlist; no aceptar redirecciones arbitrarias.
- Client Secret solo en Cloudflare Secrets.
- Scopes aprobados: `identify` y `guilds.members.read`.
- Validar issuer `https://discord.com`, token response, scopes y pertenencia/rol requerido.
- No persistir ni devolver tokens de Discord al cliente.
- Revocar el token del proveedor cuando sea posible tras verificar la identidad.
- Respuestas Discord limitadas por tamaño y validadas por tipo, longitud y rangos.
- Errores de D1 y de proveedores deben producir fallos controlados sin filtrar detalles internos.
- Las transacciones OAuth son de corta duración; TTL de diseño: 10 minutos.
- Las solicitudes de varias pestañas pueden compartir una cookie de vinculación de navegador sin invalidar las transacciones independientes.
- El callback es de un solo uso. Repeticiones y callbacks concurrentes se rechazan sin realizar un segundo intercambio de código.

### 5.2 Entorno Staging conocido

- Worker Staging: `tik-tok-reader-membership-staging`.
- Hostname configurado: `tik-tok-reader-membership-staging.rxxsk8.workers.dev`.
- Redirect URI de Staging:
  `https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback`.
- `APP_ENV=staging`.
- D1 binding esperado: `DB`.
- Scopes: `identify guilds.members.read`.

Estos valores identifican la configuración de Staging conocida; no deben reutilizarse para Producción.

### 5.3 Implementación existente frente a trabajo pendiente

En `login-acceso` existe un flujo OAuth de Staging con PKCE, state, cookie de vinculación, verificación Discord, validación de respuesta, límites de tamaño y manejo controlado de errores. El flujo actual verifica identidad/rol, pero todavía no completa por sí solo la creación de cuenta TTR, sesión propia, dispositivos, membresía interna ni Membership Lease.

La disponibilidad actual del Worker desplegado debe verificarse antes de cualquier nuevo despliegue: se han observado resultados de estado inconsistentes entre respuestas de salud de la API y una respuesta de plantilla Hello World. Este documento no declara un despliegue funcional actual basándose en esos datos contradictorios.

---

## 6. Contrato de API

Todas las rutas de negocio usarán prefijo `/v1`. Las rutas exactas podrán versionarse sin romper clientes; los contratos deben validarse con esquemas estrictos.

### 6.1 Rutas previstas

| Área | Método y ruta | Propósito |
|---|---|---|
| Salud | `GET /health` | Salud mínima del Worker |
| Estado | `GET /v1/status` | Estado de servicio no sensible |
| Discord | `GET /v1/auth/discord/start` | Iniciar OAuth |
| Discord | `GET /v1/auth/discord/callback` | Completar verificación externa |
| Cuenta | `GET /v1/account` | Consultar cuenta propia |
| Sesión | `POST /v1/sessions` | Crear sesión TTR tras autenticación y vinculación |
| Sesión | `POST /v1/sessions/refresh` | Rotar refresh token |
| Sesión | `DELETE /v1/sessions/current` | Cerrar sesión actual |
| Dispositivos | `GET /v1/devices` | Listar dispositivos propios |
| Dispositivos | `POST /v1/devices/register` | Registrar instalación y clave pública |
| Dispositivos | `DELETE /v1/devices/{deviceId}` | Revocar dispositivo |
| Dispositivos | `POST /v1/devices/{deviceId}/key-rotation` | Rotar clave de dispositivo |
| Membresía | `GET /v1/membership` | Consultar membresía propia |
| Permisos | `GET /v1/permissions` | Consultar permisos efectivos |
| Lease | `POST /v1/membership/lease` | Emitir/renovar Membership Lease |
| Invitaciones | `POST /v1/invitations` | Crear invitación GUEST |
| Invitaciones | `POST /v1/invitations/claim` | Reclamar invitación |
| Invitaciones | `DELETE /v1/invitations/{invitationId}` | Revocar invitación/relación según estado |
| Recuperación | `POST /v1/recovery` | Iniciar recuperación |
| Recuperación | `GET /v1/recovery/{recoveryId}` | Consultar estado propio |
| Recuperación | `POST /v1/recovery/{recoveryId}/cancel` | Cancelar con verificación |
| Códigos | `POST /v1/recovery-codes/regenerate` | Regenerar códigos |
| Cuenta | `POST /v1/account/deletion` | Solicitar eliminación |
| Cuenta | `POST /v1/account/deletion/cancel` | Cancelar eliminación durante el plazo |
| Seguridad | `GET /v1/security/events` | Consultar eventos propios permitidos |
| Administración | `/v1/admin/*` | Operaciones administrativas protegidas |

Las rutas son el contrato objetivo. No se afirma que todas estén implementadas.

### 6.2 Formato común de respuesta

Éxito:
- Datos mínimos requeridos por el cliente.
- `request_id` para correlación.
- `Cache-Control: no-store` en respuestas de autenticación, sesión y seguridad.

Error:
- `error.code`: código estable para el cliente.
- `error.message`: mensaje seguro y no sensible.
- `request_id`.
- `retry_after` cuando corresponda.

Códigos HTTP previstos: `400`, `401`, `403`, `404`, `409`, `429`, `500`, `503`.

No devolver stack traces, SQL, nombres de secretos, hashes internos, tokens, códigos de recuperación ni datos de otras cuentas.

### 6.3 Idempotencia y repetición

- `Request-ID` identifica una solicitud y es distinto de `Idempotency-Key`.
- Las operaciones mutables sensibles requieren una clave de idempotencia.
- La clave se vincula a cuenta, dispositivo, operación y hash de payload.
- Repetir la misma clave y payload dentro de la ventana acordada devuelve el resultado original.
- Reutilizar una clave con payload diferente se rechaza con conflicto.
- Para refresh rotation, la ventana de idempotencia prevista es de 2 minutos.
- No repetir a ciegas una operación sensible tras timeout; primero consultar/reintentar con la misma clave.

---

## 7. Sesiones y tokens TTR

### 7.1 Duraciones aprobadas

- Access token: **10 minutos**.
- Refresh token por inactividad: **30 días**.
- Vida máxima absoluta de una sesión: **90 días**.
- Rotación de refresh token: obligatoria en cada renovación.
- Ventana idempotente de rotación: **2 minutos** para reintento con la misma clave.

### 7.2 Access token

- Opaco, aleatorio, mínimo 256 bits, Base64URL.
- El backend almacena únicamente SHA-256 del token.
- Se transporta mediante `Authorization: Bearer`.
- Revocación inmediata: la solicitud protegida debe comprobar estado vigente en la fuente autoritativa.
- No usar cachés que permitan aceptar un access token revocado.
- En Android se conserva en memoria siempre que sea viable.
- Nunca se registra en logs, analytics, archivos de configuración, reportes de errores o URLs.

### 7.3 Refresh token y familias

- Refresh token aleatorio, vinculado a cuenta, dispositivo y familia de sesión.
- Android lo cifra con clave no exportable de Android Keystore.
- Backend almacena hash, nunca el token en claro.
- Cada rotación consume el token anterior y crea un sucesor de forma atómica.
- Una familia representa una cadena de rotaciones de una sesión/dispositivo.
- La estructura objetivo incluye `family_id`, `generation`, `parent_session_id`, `replaced_by_session_id`, `consumed_at`, `rotation_id`, `revoked_at`, `revocation_reason`, `created_at`, `last_rotated_at`, `expires_at` y `absolute_expires_at`.
- Mismo token anterior + misma clave idempotente en ventana válida: devolver el resultado original, sin crear una generación nueva.
- Token anterior ya consumido + clave idempotente distinta: tratar como replay confirmado/probable y revocar solo la familia afectada; registrar incidente.
- No revocar automáticamente todas las sesiones de la cuenta salvo que la investigación indique compromiso más amplio.
- La respuesta idempotente de rotación se cifra en reposo con AES-256-GCM; D1 almacena únicamente el ciphertext, nunca access/refresh tokens en claro.
- La clave `SESSION_IDEMPOTENCY_ENCRYPTION_KEY` es independiente de OAuth y de las claves de firma Lease; se suministra como Worker Secret, con 32 bytes aleatorios codificados Base64URL.
- El contexto autenticado adicional del cifrado vincula familia, solicitud de rotación, digest de solicitud y vencimiento; cada cifrado usa un IV aleatorio de 96 bits.
- El reintento idéntico dentro de 2 minutos recupera exactamente la respuesta cifrada original, pero solo mientras cuenta, dispositivo y familia continúen activos.
- Reutilizar un refresh consumido con otra clave idempotente revoca exclusivamente la familia y registra un incidente HIGH y un evento de auditoría.
- El módulo de rotación se mantiene separado de las rutas públicas hasta integrar la firma del dispositivo, nonce de un solo uso, validación central de sesión y contrato HTTP; no debe habilitarse antes de esa integración.
- La verificación de solicitudes firmadas obtiene la clave pública exclusivamente de `device_key_history` con estado `ACTIVE`, unida a un dispositivo y cuenta activos; nunca acepta una clave pública proporcionada por el cliente como autoridad.
- La firma se valida sobre el método, ruta/query exactos, hash del cuerpo sin transformar, timestamp, nonce, Request ID y Device ID.
- Solo después de validar la firma se reserva de forma atómica el nonce y Request ID en `used_nonces`; los índices únicos por dispositivo impiden la repetición entre instancias Worker.
- La reserva de nonce comprueba en la misma sentencia D1 que el dispositivo, la cuenta y el thumbprint de la clave registrada siguen activos; esto reduce la ventana TOCTOU entre verificar la firma y consumir el nonce.
- El servicio de rotación recibe el thumbprint validado junto con el Device ID, lo compara con la clave activa en la consulta de la sesión y vuelve a exigir esa misma clave activa dentro de la transacción que inserta la nueva generación.
- Si la clave se revoca o sustituye entre la verificación de firma y la transacción de rotación, la inserción condicional no crea una generación nueva.
- La expiración de sesión/familia se comprueba antes de devolver una respuesta idempotente cifrada; un reintento no puede recuperar credenciales ya vencidas.
- Si D1 no está disponible, la operación protegida falla cerrada; una verificación criptográfica válida sin reserva de nonce no autoriza la ejecución.
- El helper `authenticateSignedDeviceRequest` implementa esta secuencia, pero aún no expone ni habilita rutas públicas.
- La actualización de consumo y creación del sucesor debe ser atómica/condicional. No se acepta una secuencia donde dos renovaciones concurrentes creen dos sucesores válidos.

### 7.4 Cierre y revocación

- Cerrar sesión revoca la familia actual.
- Revocar un dispositivo revoca sus sesiones y credenciales.
- Revocar el dispositivo actual cierra sesión TTR y elimina credenciales protegidas locales.
- Los otros dispositivos continúan salvo compromiso global confirmado.
- Revocar sesión TTR no detiene LIVE automáticamente si la conexión local puede continuar segura.

---

## 8. Identidad criptográfica de dispositivos y solicitudes firmadas

### 8.1 Identidad de instalación

- Cada instalación autorizada posee identidad criptográfica propia.
- Android genera la clave privada dentro de Android Keystore y no la exporta.
- Algoritmo aprobado: **ECDSA P-256 + SHA-256**.
- El backend conserva la clave pública y su thumbprint.
- El servidor asigna un Device ID interno; estados: `PENDING`, `ACTIVE`, `PENDING_RECOVERY`, `SUSPENDED`, `REVOKED`.
- Máximo **2 dispositivos activos por cuenta**, para FREE, FULL y GUEST.
- Reinstalar no reinicia el cupo. Revocar en servidor libera el espacio.
- El dispositivo muestra nombre/plataforma, fecha de vinculación, última actividad y estado; el usuario puede revocarlo.

### 8.2 Registro y rotación de clave

- El registro utiliza un desafío aleatorio generado por servidor y firmado por la nueva clave.
- Se valida la vinculación de cuenta, sesión, plataforma y límite de dispositivos.
- Rotación: K1 firma un reto de transición y K2 demuestra posesión; servidor registra K2, marca K1 como reemplazada y conserva Device ID/cupo.
- La transición debe ser atómica.
- Si K1 se pierde, se utiliza recuperación; si está comprometida, se revoca el dispositivo y se registra incidente.

### 8.3 Firma de cada solicitud protegida

La firma cubre una representación canónica de:
- Método HTTP.
- Ruta y parámetros normalizados.
- Hash del cuerpo.
- Timestamp.
- Nonce.
- Request ID.
- Device ID.

Controles:
- Timestamp válido dentro de **±2 minutos**.
- Nonce aleatorio de al menos **128 bits**.
- Nonce de un solo uso, con registro/verificación atómica y retención mínima de **5 minutos más margen**.
- Request ID e idempotency key son independientes.
- Nonce repetido se rechaza y registra.
- El servidor valida que la clave pública pertenece al dispositivo activo y cuenta de la sesión.
- Play Integrity aporta señales de riesgo adicionales; nunca es la única defensa.

---

## 9. Recuperación de cuenta y códigos de recuperación

### 9.1 Recuperación sin otro dispositivo

1. El usuario se autentica nuevamente con Discord.
2. El backend verifica que corresponde a la identidad Discord ya vinculada.
3. Se inicia una espera de seguridad de **24 horas**.
4. Se notifica el intento por los canales compatibles y se permite cancelarlo con prueba confiable.
5. El dispositivo perdido se suspende y sus sesiones TTR se revocan al iniciar el proceso.
6. El nuevo dispositivo queda en `PENDING_RECOVERY` y no accede a funciones protegidas durante la espera.
7. Al completar el plazo, se registra una nueva identidad criptográfica y se habilita una nueva sesión.
8. La recuperación no cambia Discord, no concede FULL, no concede ADMIN y no aumenta el cupo.

### 9.2 Reglas de recuperación

- Una recuperación activa por cuenta.
- Reintentos no reinician ni aceleran el reloj.
- Un incidente grave o cuenta suspendida puede pasar a revisión manual.
- Una recuperación sospechosa puede congelarse.
- Discord comprometido: primero asegurar Discord; no enviar códigos ni notificaciones sensibles a una identidad sospechosa.
- Discord eliminado/inaccesible: proceso excepcional, evidencia reforzada y revisión; si no se prueba propiedad, no se cambia identidad.
- Una cuenta suspendida requiere revisión de SECURITY_ADMIN según permisos; SUPPORT no puede levantar la suspensión.
- FULL se conserva solo si la membresía sigue vigente después de la recuperación.
- GUEST solo continúa si su relación con el principal sigue vigente.
- ADMIN requiere revalidación reforzada.
- LIVE local continúa.

### 9.3 Códigos TTR

- Generar **10 códigos** por cuenta.
- Cada código contiene **128 bits de aleatoriedad**.
- Mostrar cada lote una sola vez; el usuario debe guardarlo offline.
- Backend almacena únicamente HMAC/verificador seguro, nunca el código en claro.
- Cada código es de un solo uso.
- Regenerar invalida todos los anteriores.
- Límites: 5 intentos fallidos por cuenta cada 15 minutos, además de límites por IP/dispositivo y retrasos progresivos.
- Los códigos recuperan la cuenta TTR, pero no cambian la identidad Discord, no conceden FULL/ADMIN y no omiten la espera de 24 horas.

### 9.4 Estados

`REQUESTED`, `IDENTITY_VERIFICATION`, `PENDING_WAIT`, `MANUAL_REVIEW`, `APPROVED`, `COMPLETED`, `CANCELLED`, `REJECTED`, `FROZEN`, `EXPIRED`.

La tabla de recuperación objetivo incluye `recovery_id`, `account_id`, `requested_at`, `status`, `reason`, `old_device_id`, `new_device_id`, `verification_method`, `wait_until`, `risk_level`, `reviewed_by`, `completed_at` y `cancelled_at`.

### 9.5 Estado de implementación en `login-acceso`

**Implementado y validado localmente por CI:**
- Migración 0010: eventos de recuperación append-only, transiciones permitidas, inmutabilidad del dispositivo perdido y de la fecha de espera, y versión del verificador HMAC.
- Servicio interno de códigos: genera diez códigos de 128 bits, guarda solo HMAC-SHA-256 versionado, consume cada código una vez y la regeneración invalida los anteriores no usados.
- Servicios internos de inicio y cancelación: iniciar requiere cuenta y dispositivo activos e identidad ya verificada por el llamador; suspende el dispositivo perdido, revoca su clave, sesiones y leases, registra auditoría y encola notificaciones. Cancelar requiere la cuenta reautenticada, deja evidencia y nunca reactiva el dispositivo perdido ni sus credenciales.
- Riesgo LOW/MEDIUM entra en espera; HIGH pasa a revisión manual; CRITICAL se congela. Todos conservan el mínimo de 24 horas.

**Pendiente antes de considerar funcional la recuperación:**
- Configurar el key ring HMAC como secreto versionado; aún no se han generado códigos reales para cuentas.
- Rate limit de intentos fallidos por cuenta/IP/dispositivo.
- Rutas autenticadas para iniciar, consultar y cancelar; todavía no hay endpoints públicos de recuperación.
- Entrega real de notificaciones; por ahora solo se crea la cola interna.
- Integrar el registro del nuevo dispositivo como `PENDING_RECOVERY` y la finalización atómica después de la espera.
- Pruebas de concurrencia entre cancelación/finalización, expiración del plazo, rollback y recuperación con Discord/código.

**Límite operativo:** CI usa SQLite efímero. No se ha aplicado la migración 0010 a D1 remoto, no se ha desplegado el Worker, no se han habilitado endpoints y no se han modificado `main` ni Android.

---

## 10. Invitaciones y membresías GUEST

- Solo una cuenta FULL vigente puede invitar.
- Cada invitado tiene su propia cuenta TTR, Discord, sesiones y dispositivos.
- El invitado no usa identidad ni credenciales del anfitrión.
- Una invitación corresponde a una persona y solo puede reclamarse una vez.
- Token de invitación con al menos **128 bits** de aleatoriedad; backend guarda hash, nunca token en claro.
- Estados: `CREATED`, `CLAIMED`, `ACTIVE`, `EXPIRED`, `REVOKED`, `SUSPENDED`.
- Máximo **2 invitados activos** por anfitrión.
- Máximo **2 invitaciones pendientes** por anfitrión.
- Duración inicial GUEST: **30 días**, renovable mientras el anfitrión mantenga FULL vigente.
- Las renovaciones quedan registradas.
- El anfitrión puede revocar al invitado inmediatamente.
- Si FULL se suspende, expira o revoca, las relaciones GUEST se suspenden; no se borran las cuentas ni la identidad Discord.
- Sustitución de invitado: periodo de sustitución de **7 días**; el invitado anterior queda suspendido, el nuevo debe autenticarse con Discord y reclamar la invitación.
- No se transfieren cuentas ni credenciales entre invitados.
- La solicitud de sustitución expira si no se completa.
- No se permiten rotaciones ilimitadas; se aplicarán límites de frecuencia y auditoría.
- Sustituir un dispositivo no consume una invitación ni sustituye un invitado.
- Cuando el anfitrión recupera FULL, se revalidan relaciones GUEST si siguen vigentes; no se reactivan permisos a ciegas.

Todas las operaciones que cuentan invitados o invitaciones pendientes deben ser atómicas y resistentes a concurrencia.

---

## 11. Membership Lease y confianza criptográfica

### 11.1 Claims

El Membership Lease será un JWS firmado ES256 y contendrá al menos:

- `lease_id`
- `account_id`
- `ttr_id` cuando corresponda al contrato de cliente
- `device_id`
- Thumbprint de la clave pública del dispositivo
- `membership_type`
- Lista explícita de `permissions`
- `policy_version`
- `issued_at`
- `expires_at`
- `absolute_session_expires_at`
- `signing_key_id` (`kid`)

### 11.2 Duración y renovación

- Vigencia offline máxima: **24 horas**.
- Renovación automática cuando queden menos de **6 horas**.
- Reintentos controlados con backoff y jitter.
- No extender expiración localmente.
- Si el backend falla y el Lease sigue vigente, conservarlo hasta su expiración.
- Si expira offline, suspender funciones protegidas; FREE y LIVE local continúan.
- La revocación se aplica al recibirla. Un dispositivo totalmente offline no puede conocer una revocación inmediata; el máximo de exposición queda limitado por la vigencia del Lease.

### 11.3 Raíz y claves operativas

- Separar clave raíz de confianza y claves operativas de firma.
- Clave raíz privada fuera de Cloudflare Worker y fuera del repositorio; su clave pública se integra como ancla de confianza en Android.
- Claves operativas privadas protegidas como secretos del Worker.
- Staging y Producción tienen raíces y claves operativas independientes.
- Registro de claves públicas firmado por la raíz, con `kid`, algoritmo, clave pública, estado (`ACTIVE`, `RETIRING`, `REVOKED`), fechas de validez y revocación.
- Rotación: generar K2, autorizar la clave pública mediante registro firmado, activar K2, conservar K1 mientras puedan existir leases válidos firmados con K1 y durante el margen definido, después retirar K1.
- Emergencia: revocar `kid`, impedir nuevos leases con esa clave, publicar registro actualizado, emitir con nueva clave y registrar incidente.
- Un dispositivo offline no conoce la revocación hasta reconectar; el Lease máximo de 24 horas limita la exposición.
- No compartir claves de actualización APK con claves de Lease ni con claves OAuth/cifrado.

---

## 12. Administración, RBAC y aprobaciones

### 12.1 Roles

- **OWNER:** autoridad administrativa máxima; cuenta permanente, protegida y exclusiva.
- **SECURITY_ADMIN:** gestiona incidentes y seguridad; puede suspender por seguridad, no conceder FULL.
- **ADMIN:** gestión operativa limitada; no puede autoelevarse ni regalar membresías.
- **SUPPORT:** soporte y diagnóstico; no concede FULL, no cambia identidad Discord ni levanta suspensiones.
- **AUDITOR:** lectura de información autorizada; no modifica datos ni auditoría.

ADMIN es independiente de los planes FREE/FULL/GUEST.

### 12.2 Controles

- MFA obligatorio para todo acceso administrativo.
- OWNER utiliza FIDO2 principal y de respaldo, guardadas por separado, y una llave de recuperación independiente.
- Sesiones administrativas cortas, revocables y auditadas.
- Doble aprobación independiente para operaciones sensibles.
- Quien solicita no puede aprobar su propia acción.
- Aprobaciones ligadas a digest de acción, objetivo, parámetros, expiración y actor; cualquier cambio invalida la aprobación.
- Nadie puede borrar o modificar auditoría.
- SECURITY_ADMIN no concede FULL.
- ADMIN/SUPPORT no regalan ni cambian membresías; excepciones solo OWNER con auditoría y doble control cuando corresponda.
- Solo OWNER desactiva completamente Admin Safe Mode.
- La recuperación OWNER requiere proceso independiente; Team/Support no puede apropiarse de la cuenta.

### 12.3 Admin Safe Mode y Emergency Security Mode

Admin Safe Mode restringe cambios administrativos de alto riesgo, congela aprobaciones sospechosas y preserva vistas de solo lectura autorizadas. Alertas automáticas solo aplican restricciones limitadas y predefinidas.

Emergency Security Mode es una respuesta global de seguridad:
- Bloquea nuevas concesiones de FULL/GUEST.
- Bloquea invitaciones, recuperaciones sensibles y cambios administrativos de alto riesgo.
- Permite revocar sesiones/dispositivos comprometidos.
- Conserva la última configuración segura conocida.
- Registra todas las acciones.
- No apaga LIVE ni las funciones gratuitas locales.
- Puede activarse de inmediato por roles expresamente autorizados para contención.
- La desactivación global queda reservada al OWNER después de validar que el incidente está controlado.

---

## 13. Modelo de datos D1

### 13.1 Tablas existentes en la migración inicial

La migración `backend/migrations/0001_initial.sql` incluye:

- `accounts`
- `external_identities`
- `memberships`
- `membership_permissions`
- `devices`
- `auth_sessions`
- `invitations`
- `guest_relationships`
- `guest_replacement_periods`
- `recovery_codes`
- `provider_events`
- `audit_events`
- `admin_role_assignments`
- `admin_action_approvals`
- `security_incidents`

La migración `backend/migrations/0002_discord_oauth_transactions.sql` agrega:

- `oauth_transactions`
- `oauth_rate_limits`

La existencia del SQL no prueba por sí sola que todas las migraciones se hayan aplicado a una base concreta. Debe comprobarse por entorno.

### 13.2 Modelo objetivo por dominios

| Dominio | Tablas actuales/objetivo |
|---|---|
| Identidad | `accounts`, `external_identities` |
| Membresías | `memberships`, `membership_permissions`, `membership_policy_versions` |
| Dispositivos | `devices`, `device_key_history`, `device_challenges` |
| Sesiones | `auth_sessions`, `session_families`, `refresh_rotation_requests` |
| Seguridad de solicitudes | `used_nonces`, `idempotency_records`, `rate_limit_events` |
| Recuperación | `account_recoveries`, `recovery_codes`, `recovery_notifications` |
| Invitaciones | `invitations`, `guest_relationships`, `guest_replacement_periods` |
| Leases y claves | `lease_issuance_records`, `signing_key_registry`, `trusted_key_sets` |
| Administración | `admin_role_assignments`, `admin_action_approvals`, `admin_safe_mode` |
| Auditoría | `audit_events`, `security_incidents`, `security_event_outbox` |
| Proveedores | `provider_events`, `oauth_transactions`, `oauth_rate_limits` |
| Eliminación | `account_deletion_requests`, `data_erasure_jobs` |

Los nombres son el modelo lógico objetivo. Durante implementación se podrán consolidar tablas si se preservan todas las garantías, restricciones y trazabilidad.

### 13.3 Ajustes necesarios sobre el esquema actual

La tabla actual `auth_sessions` no contiene todavía todo el modelo de familia/generación. Se deberá ampliar para soportar:
- `family_id`
- `generation`
- `parent_session_id`
- `replaced_by_session_id`
- `consumed_at`
- `rotation_id`
- `revocation_reason`
- `absolute_expires_at`

También se deberá:
- Representar de forma inequívoca la expiración por inactividad de 30 días y el máximo absoluto de 90 días.
- Modelar las familias y operaciones idempotentes de refresh.
- Añadir estados y rotación de claves de dispositivos.
- Garantizar dos dispositivos activos como máximo por cuenta mediante transacciones/restricciones.
- Corregir invitaciones y relaciones GUEST para soportar dos invitados activos, dos invitaciones pendientes, renovaciones de 30 días y sustitución de 7 días.
- Añadir recuperación con espera, estado PENDING_RECOVERY y notificaciones.
- Añadir registro de claves de firma, leases, política versionada y Safe Mode.
- Añadir mecanismos persistentes de idempotencia y registro de eventos de seguridad.
- Asegurar que una restauración antigua no reactive sesiones, dispositivos, membresías, claves o permisos revocados.

No se harán migraciones destructivas para adaptar datos. Usar patrón expandir → migrar/transformar → validar → contraer, con compatibilidad temporal cuando existan clientes antiguos.

---

## 14. Durable Objects y coordinación

Durable Objects no son obligatorios en todas las rutas.

Se utilizarán cuando la coordinación consistente sea necesaria, por ejemplo:
- Rate limits compartidos que no puedan resolverse con garantías suficientes en D1.
- Exclusión mutua o secuenciación de operaciones concurrentes específicas.
- Coordinación de invitaciones/reemplazos si la transacción D1 no satisface los invariantes requeridos.
- Coordinación temporal de recuperación o estado de emergencia cuando se necesite un único punto de serialización.

D1 seguirá siendo la fuente persistente de verdad. Los datos críticos deben poder reconstruirse desde D1 o desde backups/eventos independientes. La indisponibilidad de DO bloqueará únicamente las operaciones que dependan de su coordinación; no se concederán permisos por fallback.

---

## 15. Defensa de API, rate limits y errores

### 15.1 Capas

Cloudflare Edge/WAF → Worker → autenticación → firma/dispositivo/nonce/timestamp → idempotencia → autorización central → D1/DO → auditoría.

Controles:
- Rate limits por IP, cuenta, dispositivo y operación.
- Validación estricta de tipos, tamaños, rutas y contenido.
- Consultas parametrizadas.
- Límites de cuerpo, tiempo y recursos.
- Protección replay.
- Retrasos progresivos.
- Circuit breaker por dependencia.
- Logs sin secretos, tokens, cookies, códigos ni cuerpos completos.
- IP no es evidencia suficiente por sí sola; considerar NAT y redes compartidas.

### 15.2 Límites iniciales propuestos

| Operación | Límite inicial |
|---|---:|
| Inicio de Discord OAuth | 5 intentos / 15 min / IP |
| Recuperación fallida | 5 / 15 min / cuenta |
| Códigos de recuperación | 5 / 15 min / cuenta |
| Refresh de sesión | 10 / min / dispositivo |
| Solicitud de Lease | 6 / min / dispositivo |
| Registro de dispositivo | 5 / hora / cuenta |
| Revocación de dispositivo | 5 / 15 min / cuenta |
| Invitaciones | 10 / hora / anfitrión |

Son valores iniciales sujetos a medición y ajuste. Los límites adicionales por endpoint, IP y riesgo no deben permitir que un error aislado bloquee permanentemente una cuenta.

### 15.3 Errores

- `400`: solicitud inválida.
- `401`: autenticación ausente o inválida.
- `403`: autenticado pero sin autorización.
- `404`: recurso no disponible o no visible.
- `409`: conflicto, replay o idempotencia incompatible.
- `429`: límite excedido; incluir `Retry-After` cuando corresponda.
- `500`: error interno genérico.
- `503`: dependencia crítica no disponible o fallo controlado.

Nunca convertir un fallo de D1, firma o política en una autorización permisiva.

---

## 16. Privacidad, cifrado, retención y eliminación

### 16.1 Minimización

- No guardar contraseñas Discord ni tokens OAuth.
- No almacenar cookies, credenciales ni tokens TikTok.
- No enviar comentarios LIVE, regalos, likes o grabaciones al backend por defecto.
- No almacenar contenido LIVE en la base de membresías.
- No registrar secretos, access/refresh tokens, códigos de recuperación, cookies, claves privadas ni cuerpos completos.
- Identificadores operativos se seudonimizan cuando sea posible.
- Logs mínimos: request ID, operación, cuenta/dispositivo si aplica, fecha, resultado, gravedad y motivo normalizado.

### 16.2 Cifrado

- TLS obligatorio; rechazar HTTP inseguro.
- Tokens TTR: hashes SHA-256 en backend.
- Códigos de recuperación: HMAC/verificador.
- Claves privadas Android: Android Keystore.
- Claves de firma backend: secretos protegidos por entorno.
- Datos sensibles recuperables: cifrado AES-256-GCM con envelope encryption, nonce único y versionado de claves.
- Backups: AES-256-GCM y claves maestras separadas del almacenamiento de backups.
- No reutilizar claves entre Staging/Producción ni entre firma de Lease, actualización APK y cifrado de datos.

### 16.3 Retenciones iniciales propuestas

| Dato | Retención de diseño |
|---|---|
| OAuth transactions | TTL de 10 minutos; limpieza posterior |
| Nonces | Al menos 5 minutos más margen de seguridad |
| Sesiones activas | Hasta expiración o revocación |
| Sesiones revocadas | 90 días |
| Invitaciones expiradas | 90 días |
| Recuperaciones | 1 año |
| Auditoría de seguridad/administración | 1 año mínimo |
| Logs técnicos | 30 días |
| Solicitud de eliminación | 30 días de espera |
| Backups | Política escalonada independiente |

Los plazos deberán revisarse por necesidad operativa, costo y obligaciones legales. No son una afirmación de cumplimiento legal universal.

### 16.4 Eliminación de cuenta

- Estado `PENDING_DELETION` durante **30 días**.
- Al iniciar: revocar sesiones y dispositivos según la política.
- Permitir cancelación dentro del plazo mediante verificación.
- Al finalizar: eliminar o anonimizar por categoría, salvo retención justificada por seguridad/obligación legal.
- Backups se purgan según su ciclo; no se promete eliminación instantánea de todas las copias históricas.
- La eliminación y la cancelación quedan auditadas.
- Relaciones GUEST se suspenden/reconcilian según la vigencia del principal.

### 16.5 Exportación

Exportación autenticada, temporal y limitada a datos del usuario. No incluir claves privadas, tokens, secretos, datos ajenos ni detalles internos que faciliten ataques.

---

## 17. Backups, restauración y recuperación ante desastre

### 17.1 Objetivos iniciales

| Dominio | RPO objetivo | RTO objetivo |
|---|---:|---:|
| Cuentas y membresías | 15 minutos | 2 horas |
| Sesiones y dispositivos | 5 minutos | 1 hora |
| Auditoría | 15 minutos | 4 horas |
| Claves raíz/operativas | Sin pérdida de material de confianza | Recuperación objetivo 2 horas |

Estos son objetivos de diseño, no SLA garantizados. Deben validarse con las capacidades y límites reales de Cloudflare y del almacenamiento elegido.

### 17.2 Estrategia

- Tres niveles: backup/recuperación D1, exportaciones cifradas externas y copias independientes para desastre.
- Exportaciones cada 6 horas con retención propuesta de 30 días.
- Copia diaria con retención de 90 días.
- Copia mensual con retención de 12 meses.
- Código y configuración versionados en Git.
- Eventos críticos de seguridad y revocación conservados de forma independiente, continua o en lotes, con retención propuesta de 12 meses.
- Manifiesto de backup con fecha, versión de esquema, tamaño, SHA-256 y estado de validación.
- Cifrado AES-256-GCM; claves de datos y clave maestra separadas.
- No respaldar indiscriminadamente secretos, tokens activos ni claves privadas.

### 17.3 Evitar resurrección de permisos

Una restauración puede reintroducir un estado antiguo. Por ello:
- Mantener un registro de seguridad independiente de revocaciones, suspensiones, cambios de membresía, claves e incidentes.
- Restaurar snapshot y reproducir/reconciliar eventos posteriores.
- Eventos idempotentes y verificables.
- Sesiones restauradas no se confían automáticamente; invalidar familias dudosas.
- Reconstruir DO desde estado persistente; iniciar en modo restrictivo.
- No restaurar permisos revocados ni claves retiradas por el simple hecho de aparecer en un snapshot.

### 17.4 Procedimiento

Declarar incidente → contener → seleccionar copia → restaurar en entorno aislado → verificar integridad → reconciliar eventos de seguridad → validar cuentas/sesiones/permisos → aprobación → reabrir gradualmente → supervisar.

---

## 18. Continuidad, disponibilidad y modo offline

### 18.1 Estados del sistema

- `ONLINE`
- `DEGRADED`
- `OFFLINE`
- `RECOVERY`
- `SECURITY_LOCKDOWN`

### 18.2 Reglas offline

- FREE y LIVE local continúan.
- FULL/GUEST protegidos solo con Lease firmado y vigente.
- Administración, invitaciones, recuperación y cambios de membresía requieren backend.
- No conceder permisos nuevos durante una caída.
- Si el Lease expira offline, suspender capacidades protegidas sin apagar LIVE.
- Conservar la última configuración válida firmada; no restaurar permisos revocados.
- Manipulación sospechosa del reloj suspende funciones protegidas offline hasta nueva verificación.
- Al reiniciar el dispositivo, no confiar en una referencia monotónica antigua sin revalidación; establecer una nueva referencia confiable al reconectar.

### 18.3 Fallos por dependencia

| Dependencia | Comportamiento seguro |
|---|---|
| Worker | No nuevas autenticaciones ni concesiones; conservar Lease vigente |
| D1 | No confirmar cambios de cuenta, sesión, membresía o permiso |
| Discord | No completar nueva autenticación ni verificación externa |
| Durable Objects | Bloquear solo operaciones que requieran coordinación DO |
| DNS/Internet | Aplicar política offline y vigencia del Lease |
| Servicio de firma | No emitir Lease no firmado ni aceptar clave desconocida |
| GitHub | No realizar nuevas publicaciones; app instalada sigue funcionando |
| Backups | Alertar y bloquear cambios destructivos si no hay protección suficiente |

### 18.4 Resiliencia

- Circuit breaker CLOSED/OPEN/HALF_OPEN por dependencia.
- Umbral inicial: 5 fallos en 30 segundos, sujeto a validación.
- Retry exponencial con jitter y respeto a `Retry-After`.
- No reintentar operaciones sensibles a ciegas.
- Cola local solo para operaciones seguras/idempotentes o telemetría consentida; nunca ejecutar acciones sensibles pendientes automáticamente al reconectar.
- Secuencia de reconexión: red → backend → sesión → claves → dispositivo → política/membresía → revocaciones → Lease → cola segura.
- Abstracción de proveedor para migración futura sin desplegar múltiples proveedores desde el inicio.

### 18.5 Objetivos de disponibilidad

- API identidad/membresías/sesiones: objetivo 99.9%.
- Panel e invitaciones: objetivo 99.5%.
- Son objetivos internos, no SLA público garantizado.

---

## 19. Actualizaciones seguras de Android y backend

### 19.1 Canales separados

- Canales Android y backend independientes.
- Canales de app: STAGING, BETA y STABLE.
- Claves y manifiestos separados por canal/entorno.
- No permitir que un artefacto Staging se presente como Stable.
- Android conserva la identidad de paquete y certificado oficial.

### 19.2 Manifiesto Android

Manifiesto autenticado con firma digital Ed25519 y campos mínimos:
- `app_id`
- `channel`
- `version_name`
- `version_code`
- `minimum_supported_version`
- `package_name`
- `apk_sha256`
- `apk_size`
- `certificate_digest`
- URL de descarga
- fechas de publicación/validez
- `key_id`
- notas de versión

SHA-256 comprueba integridad, pero la firma del manifiesto autentica al publicador. Android verifica firma, canal, vigencia, hash, certificado y firma APK del Package Manager.

### 19.3 Claves y anti-rollback

- Clave raíz de actualización privada offline; clave pública integrada en Android.
- Clave operativa de manifiesto independiente.
- Claves de actualización separadas de claves de Membership Lease.
- Version code monotónico y versión mínima por canal.
- Backend puede bloquear versiones vulnerables para operaciones protegidas.
- Una caída backend no bloquea por sí sola una app válida.
- Nunca instalar APK con firma distinta de la identidad oficial.
- No desinstalar silenciosamente ni sustituir datos para cambiar firma.
- Correcciones se publican con version code superior.

### 19.4 Rollout y backend

- Rollout interno → 5% → 25% → 50% → 100%, según telemetría y errores.
- Detener rollout ante anomalías.
- APK temporal/verificación antes de instalar; preservar datos.
- GitHub Actions con permisos mínimos, dependencias fijadas, análisis y aprobaciones.
- Despliegue backend valida commit, tests, TypeScript, migraciones, secretos, entorno objetivo y health check.
- Migraciones expand/transform/contract.
- Rollback de código no deshace revocaciones ni restaura privilegios.
- Compatibilidad versionada entre Android y API.

---

## 20. Procedimientos de emergencia

### 20.1 Niveles de gravedad

- **SEV-0 Crítico:** clave raíz comprometida, falsificación de permisos, control administrativo tomado o exposición masiva.
- **SEV-1 Alto:** cuenta administrativa comprometida, robo de sesiones, dispositivo vulnerado o filtración limitada.
- **SEV-2 Medio:** abuso de invitaciones, fuerza bruta, anomalías de recuperación o permisos.
- **SEV-3 Bajo:** errores aislados o alertas informativas sin impacto confirmado.

La clasificación se basa en impacto y alcance, no solo en la alerta inicial.

### 20.2 Robo o filtración de claves

- Clave operativa Lease: revocar `kid`, activar clave autorizada nueva, publicar registro firmado y revisar leases.
- Clave raíz: activar recuperación extraordinaria de confianza, publicar nueva raíz por mecanismo seguro y revisar dispositivos afectados.
- Secreto OAuth: rotar, invalidar configuración anterior y revisar autenticaciones.
- Claves de cifrado: detener operaciones afectadas, evaluar exposición y rotar con procedimiento de envelope encryption.
- Clave de actualización: detener distribución, revocar clave, bloquear manifiestos afectados y reconstruir confianza.
- No enviar claves privadas por Discord ni almacenarlas en GitHub.

### 20.3 Cuenta o dispositivo comprometido

1. Marcar cuenta/dispositivo como sospechoso.
2. Revocar sesiones y credenciales afectadas.
3. Invalidar familias refresh correspondientes.
4. Conservar evidencia.
5. Revisar cambios recientes de membresía, permisos, invitaciones y dispositivos.
6. Exigir nueva autenticación/recuperación según riesgo.
7. Aislar selectivamente: no cerrar automáticamente otros dispositivos si no hay evidencia de compromiso global.
8. Mantener LIVE local cuando pueda continuar de forma segura.

### 20.4 Administración comprometida

- Suspender privilegios administrativos de la cuenta sospechosa.
- Revocar sesiones administrativas.
- Congelar aprobaciones pendientes iniciadas por ella.
- Revisar acciones del periodo sospechoso.
- Exigir MFA/FIDO2 y nueva autenticación.
- Requerir revisión independiente antes de restaurar privilegios.
- Ante posible colusión, congelar operaciones sensibles y requerir OWNER mediante mecanismo independiente.

### 20.5 Filtración de datos

- Determinar datos, alcance, duración y usuarios afectados.
- Contener el origen.
- Revocar credenciales expuestas.
- Preservar evidencia sin duplicar secretos.
- Notificar conforme a obligaciones legales aplicables.
- Documentar causa, correcciones y prevención.

### 20.6 Backend o servicio caído

No autenticar ni conceder permisos nuevos si no se puede verificar. Conservar Lease vigente, bloquear operaciones que dependen del servicio y mantener LIVE local.

### 20.7 Actualización maliciosa

- Detener distribución.
- Marcar versión como comprometida.
- Revocar clave/manifiesto afectado cuando proceda.
- Bloquear versión vulnerable para operaciones protegidas si el backend está disponible.
- Publicar corrección con version code superior y cadena de firma válida.
- No desinstalar ni reemplazar silenciosamente la app.

### 20.8 Recuperación de operación

Contención → investigación → restauración aislada → reconciliación de revocaciones → validación de identidad/claves/sesiones/permisos → reapertura gradual → supervisión → cierre documentado.

### 20.9 Expediente del incidente

Cada incidente incluye ID, severidad, detección, resolución, componentes, cuentas/dispositivos afectados mediante IDs internos, contención, actores, revocaciones, evidencias protegidas, causa, medidas y aprobador del cierre.

### 20.10 Criterios de cierre

- Causa identificada o riesgo residual documentado.
- Credenciales comprometidas revocadas/sustituidas.
- Sesiones y dispositivos revisados.
- Membresías y permisos verificados.
- Datos restaurados y validados cuando corresponda.
- Evidencias protegidas.
- Usuarios notificados cuando proceda.
- Medidas preventivas asignadas.
- Responsable de cierre identificado.

---

## 21. Team Control Center y soporte

El Team Control Center será una aplicación web separada, con autenticación reforzada, MFA/FIDO2, sesiones cortas, revocación, CSRF/XSS protections, permisos por acción y auditoría.

- SUPPORT consulta tickets y datos mínimos de diagnóstico.
- ADMIN realiza operaciones operativas permitidas.
- SECURITY_ADMIN gestiona incidentes y suspensiones de seguridad.
- AUDITOR tiene lectura autorizada.
- OWNER controla operaciones extraordinarias.
- Ningún rol puede borrar auditoría.
- Ningún administrador puede elevarse a sí mismo.
- Las acciones sensibles requieren doble aprobación independiente.
- Tickets no deben incluir tokens, cookies, contraseñas, códigos ni secretos.
- Notificaciones no contienen credenciales ni información que permita tomar la cuenta.

---

## 22. Aislamiento absoluto del motor TikTok LIVE

La capa de identidad/membresías no debe:
- Detener, reiniciar ni modificar el conector TikTok LIVE.
- Desconectar LIVE al fallar el backend o revocar sesión TTR.
- Introducir llamadas de red por cada evento LIVE.
- Bloquear colas de comentarios, TTS/Piper, regalos, likes o estadísticas locales.
- Enviar contenido LIVE al backend por defecto.
- Usar el motor LIVE como mecanismo de autenticación o almacenamiento de tokens.

La integración se realizará en puntos de entrada de funciones protegidas y en la UI. La conexión LIVE y las funciones locales permanecerán aisladas. Si un permiso FULL/GUEST deja de ser válido, se suspende esa capacidad protegida, no el motor LIVE completo.

---

## 23. Configuración, variables y secretos por entorno

### 23.1 Principios

- Valores públicos de configuración se guardan como Variables.
- Credenciales y material sensible se guardan como Secrets.
- Nunca incluir valores reales en Git, APK, documentación, logs o mensajes.
- Separar Staging y Producción.
- Restringir workflows a ramas y environments previstos.
- No solicitar al usuario que pegue secretos en el chat.

### 23.2 Configuración conocida de Staging

Variables conocidas:
- `APP_ENV=staging`
- `DISCORD_CLIENT_ID`
- `DISCORD_GUILD_ID`
- `DISCORD_REQUIRED_ROLE_ID`
- Cloudflare Account ID como variable del repositorio cuando se requiere para CI.

Secrets conocidos:
- `DISCORD_CLIENT_SECRET` en Worker Staging y GitHub Environment `staging`.
- `CLOUDFLARE_API_TOKEN` en GitHub Secrets.

La cuenta de GitHub configuró el environment `staging` restringido a `login-acceso` y con Required Reviewer. Estos ajustes deben verificarse en GitHub antes de depender de ellos en un despliegue.

### 23.3 Variables futuras

El documento de implementación deberá inventariar nombres, finalidad, entorno, tipo (Variable/Secret), servicio consumidor, rotación y procedimiento de validación. No registrar valores de secretos.

---

## 24. Plan de implementación

1. **Cerrar contratos y esquema:** validar API, modelo D1, restricciones, índices, migraciones y transiciones.
2. **Completar identidad:** Discord OAuth, cuentas TTR y vínculo de identidad.
3. **Dispositivos:** registro, desafíos, clave ECDSA, firma, nonce, revocación y límite de dos.
4. **Sesiones:** access 10 min, refresh 30 días de inactividad, máximo 90 días, rotación y replay.
5. **Membresías y Lease:** FREE/FULL/GUEST, permisos granulares, política versionada y firma ES256.
6. **Invitaciones y recuperación:** límites GUEST, sustitución, códigos, espera de 24 h y notificaciones.
7. **Administración:** RBAC, MFA/FIDO2, aprobaciones, Safe Mode y Emergency Security Mode.
8. **Privacidad/continuidad:** exportación, eliminación, backups, restore, observabilidad y recuperación.
9. **Team Control Center:** panel web y operaciones administrativas.
10. **Integración Android:** identidad, dispositivos, membresía y UI, sin alterar LIVE/comentarios/TTS/regalos/likes.
11. **Auditoría integral y pruebas con personas:** al final, con todos los módulos integrados.
12. **Corrección de hallazgos y producción:** solo después de las aprobaciones y validaciones correspondientes.

Durante la implementación se realizarán comprobaciones mínimas de cada componente para evitar acumular errores. No se sustituirán por ellas las pruebas integrales finales.

---

## 25. Criterios de aceptación por módulo

Un módulo no se considera terminado solo porque exista un endpoint o una tabla. Debe cumplir:

### Identidad/OAuth
- PKCE, state, callback único y redirect allowlist.
- Validación Discord y no exposición de tokens.
- Alta/vinculación de cuenta segura.
- Errores controlados y rate limit.

### Dispositivos
- Clave privada no exportable.
- Prueba de posesión.
- Firma verificada server-side.
- Timestamp, nonce y anti-replay.
- Máximo dos dispositivos y revocación efectiva.

### Sesiones
- Access token opaco de 10 minutos.
- Refresh rotation atómica.
- Inactividad 30 días y máximo 90 días.
- Idempotencia de 2 minutos.
- Replay revoca solo la familia afectada.
- Revocación comprobada en solicitudes protegidas.

### Membresías/Lease
- Permisos calculados en backend.
- Lease ES256 ligado a cuenta/dispositivo/clave.
- Máximo 24 horas offline y renovación bajo 6 horas.
- Rotación/revocación de claves.
- Permisos desconocidos denegados.

### GUEST
- Dos invitados activos y dos invitaciones pendientes máximo.
- Invitación un uso.
- GUEST 30 días, renovable mientras principal FULL.
- Sustitución de 7 días, sin transferencias ni rotaciones ilimitadas.
- Suspensión/revalidación ante cambio del principal.

### Recuperación
- Espera de 24 horas.
- Dispositivo pendiente sin funciones protegidas.
- Diez códigos de 128 bits, verificador/HMAC, un uso.
- Límites, notificaciones, cancelación y auditoría.
- No cambio de Discord ni concesión FULL/ADMIN.

### Administración
- MFA/FIDO2 según rol.
- RBAC por operación.
- Doble aprobación independiente.
- Auditoría no modificable.
- Solo OWNER desactiva Emergency Security Mode global.

### Privacidad/continuidad
- Sin secretos en logs.
- Exportación/eliminación controladas.
- Backups cifrados e integridad verificada.
- Reconciliación de revocaciones tras restore.
- LIVE independiente de backend.

### Actualizaciones
- APK oficial firmado.
- Manifiesto firmado Ed25519.
- SHA-256, certificado, canal y anti-rollback.
- Rollout progresivo y rollback seguro.

---

## 26. Estado real del repositorio y del backend

Esta sección refleja el estado conocido al consolidar el diseño. Debe actualizarse con inspección real antes de cada despliegue.

### 26.1 Implementado en `login-acceso`

- Worker TypeScript de Membership API.
- Rutas de inicio y callback Discord OAuth.
- Authorization Code + PKCE S256.
- State de un solo uso y transacciones OAuth persistidas.
- Cookie de vinculación `__Host-ttr_oauth_bind`, Secure, HttpOnly, SameSite=Lax y Path=/.
- Verificación del issuer Discord.
- Comprobación de `identify` y `guilds.members.read`.
- Comprobación de guild/rol configurado.
- No persistencia ni devolución de tokens Discord al cliente.
- Lectura JSON limitada a 16 KiB y validación de token response.
- Reutilización de cookie de vinculación válida entre pestañas, manteniendo transacciones separadas.
- Fallos D1 controlados y pruebas de callback repetido/concurrente.
- Migraciones `0001_initial.sql`, `0002_discord_oauth_transactions.sql` y `0003_identity_sessions_security.sql` en el repositorio.
- La migración `0003_identity_sessions_security.sql` añade el esquema base de familias de sesión/rotación, estados y límites de dispositivos, historial de claves, challenges, nonces, idempotencia, recuperaciones, leases, registro de claves, límites GUEST, eliminación y modos de seguridad.
- Workflow de backend con TypeScript estricto, pruebas y validación de migraciones.

### 26.2 Validación CI conocida

El último estado conocido de CI reportó:
- TypeScript estricto: correcto.
- 18 pruebas: 18 aprobadas, 0 fallidas.
- Tres migraciones validadas.
- 32 tablas requeridas verificadas por el validador de migraciones.
- El validador en SQLite en memoria comprobó límites de dos dispositivos activos, dos invitados activos, dos invitaciones pendientes, unicidad de generación por familia de sesión y restricciones de identidad/OWNER.
- Commit conocido: `cb7eac012d3715e2e65ac5af7233727853fa5a8d`, asociado a la prueba de replay concurrente OAuth.

Estos resultados corresponden al run conocido y no sustituyen una nueva ejecución después de cambios posteriores.

### 26.3 Pendiente de implementación

La migración 0003 crea estructura y restricciones de base de datos, pero no implementa por sí sola los flujos de negocio ni significa que se haya aplicado a D1 Staging.

- Creación/vinculación completa de cuentas TTR.
- Servicios de sesión TTR, access tokens y refresh rotation.
- Escritura/consumo transaccional de familias de sesión e idempotencia.
- Registro de dispositivos, challenges, firmas ECDSA y anti-replay de solicitudes.
- Servicios de membresías y permisos efectivos.
- Emisión/verificación de Membership Lease ES256 y gestión de claves.
- Servicios de invitaciones GUEST, renovaciones y sustituciones.
- Recuperación completa, espera, códigos y notificaciones.
- RBAC/MFA/Admin Safe Mode/Emergency Security Mode.
- Privacidad, exportación y eliminación.
- Backups y recuperación de desastre.
- Team Control Center.
- Integración Android.
- Auditoría integral y pruebas con personas.

### 26.4 Migraciones y despliegue

- La migración OAuth `0002_discord_oauth_transactions.sql` se reportó aplicada en D1 Staging en un contexto previo.
- La migración `0003_identity_sessions_security.sql` está versionada y pasó el validador CI contra SQLite en memoria; **no se ha ejecutado en D1 remoto**.
- La aplicación de `0001_initial.sql` no debe darse por confirmada sin inspección del esquema de D1 Staging.
- El estado desplegado del Worker ha tenido observaciones contradictorias; verificar `/health`, bindings y versión activa antes de cualquier nuevo despliegue.
- No ejecutar migraciones ni despliegues por el solo hecho de actualizar este documento.
- No desplegar Producción ni modificar `main`.

---

## 27. Decisiones operativas pendientes antes de Producción

No son decisiones que bloqueen el cierre del diseño, pero sí requisitos de preparación:

- Verificar estado real de Worker y D1 Staging.
- Confirmar aplicación de cada migración por entorno.
- Validar límites, costos y capacidades reales de D1/DO/backups.
- Configurar claves raíz/operativas en procedimiento offline y seguro.
- Confirmar política final de retención con obligaciones legales aplicables.
- Definir proveedor y ubicación de backups externos.
- Validar DNS, dominio HTTPS, App Links y `assetlinks.json` cuando se adopte dominio propio.
- Definir canal de notificación privada y soporte.
- Definir rollout y monitoreo de producción.
- Ejecutar pruebas integrales y auditoría con personas antes del lanzamiento público.

---

## 28. Historial de decisiones y control de cambios

Este documento es la referencia maestra de arquitectura. Si una decisión cambia:
1. Registrar qué decisión anterior se sustituye.
2. Explicar motivo, impacto en seguridad, datos y compatibilidad.
3. Actualizar API, D1, estados, permisos y criterios afectados.
4. Añadir migración compatible si se modifica persistencia.
5. Mantener trazabilidad del commit y revisión.
6. No cambiar Producción ni Android por consecuencia implícita de una actualización documental.

La arquitectura solo se considera lista para iniciar una fase de implementación cuando los contratos de esa fase están claros y sus dependencias identificadas. La finalización de diseño no equivale a aprobación de despliegue ni a autorización de Producción.


### 26.4 Implementación inicial de solicitudes firmadas por dispositivo

Se incorporó una primera capa criptográfica reutilizable en `backend/src/security/device-request-signature.ts`:

- ECDSA P-256 con SHA-256 mediante Web Crypto.
- Clave pública JWK EC/P-256; se rechaza material privado (`d`).
- Formato de firma de transporte definido como IEEE-P1363 `r || s` de 64 bytes codificado Base64URL. El cliente Android deberá convertir la firma DER de su proveedor criptográfico a este formato antes de enviarla.
- Mensaje canónico ligado a método HTTP, ruta y query exactas, SHA-256 del cuerpo, timestamp, nonce, request ID y device ID.
- Ventana temporal estricta de ±120 segundos.
- Nonce con al menos 128 bits de entropía.
- Límites de tamaño y validación estricta de ruta, método, identificadores, clave y firma.

Se incorporó `backend/src/security/nonce-store.ts` para reservar el nonce en D1 mediante un único `INSERT ... ON CONFLICT DO NOTHING RETURNING`. Las restricciones únicas de `used_nonces` impiden repetir nonce o request ID por dispositivo incluso ante concurrencia entre Workers. La retención inicial es de cinco minutos. Los errores D1 se propagan para que el adaptador HTTP responda de forma cerrada (503); no se permite continuar con la operación protegida si D1 no confirma la reserva.

**Estado actualizado:** la autenticación firmada ya se conecta al adaptador HTTP de renovación de sesión. La secuencia del endpoint es firma con la clave pública activa almacenada en D1 → reserva atómica de nonce/request ID → rate limit por dispositivo → rotación de refresh. Esta ruta permanece deshabilitada por una compuerta explícita de Staging; no se considera disponible para clientes ni desplegada. Las demás rutas protegidas siguen cerradas hasta contar con sus propios controles.

Pruebas añadidas cubren firma válida, alteración de cuerpo/ruta, timestamp vencido, nonce débil, clave privada suministrada, codificación de firma incorrecta, reserva única, replay de nonce, replay de request ID y fallo D1.


### 26.5 Primitivas de tokens opacos de sesión

Se incorporó `backend/src/security/session-tokens.ts` con utilidades criptográficas y de política temporal:

- Access token opaco de 256 bits, Base64URL, vigencia de 10 minutos.
- Refresh token opaco de 256 bits, con inactividad máxima de 30 días.
- Vida absoluta de familia de sesión de 90 días.
- Persistencia exclusiva de hashes SHA-256; el token en claro solo se devuelve al proceso emisor para entrega única al cliente.
- El vencimiento por inactividad nunca puede superar la fecha absoluta de la familia.
- Verificación estricta de formato al recibir un token y comprobación de ambos límites temporales.

Estas primitivas ya se conectaron a los servicios D1 de creación, autenticación y revocación de familias, así como al servicio de rotación atómica de refresh. La validación de access token está disponible como servicio interno; todavía no se ha habilitado un conjunto general de rutas protegidas. La ruta HTTP de refresh es la primera integración y permanece bloqueada por feature flag.


### 26.6 Esquema de generaciones de sesión

Se añadió `backend/migrations/0004_session_generation_tokens.sql` para completar el almacenamiento por generación:

- Hash único del access token y su expiración independiente de la expiración refresh.
- Índice que permite una sola generación refresh vigente/no consumida por familia.
- Secuencia de generaciones contigua (0, 1, 2...) validada por trigger.
- Vinculación de cada generación con la misma cuenta y dispositivo de su familia.
- Índices de consulta por expiración de access token y por historial de rotaciones.

El validador de migraciones ahora debe comprobar también que no se reutilicen hashes de access token, que no coexistan dos generaciones actuales, que no se salten generaciones y que una generación no pueda cambiar de cuenta/dispositivo.


### 26.7 Contrato HTTP de renovación de sesión (implementación inicial cerrada)

Se incorporó `backend/src/security/session-refresh-route.ts` y se conectó desde `backend/src/index.ts` mediante `POST /v1/sessions/refresh`.

**Compuerta de disponibilidad**
- Requiere `APP_ENV=staging`, el hostname exacto de Worker Staging y `SESSION_REFRESH_ENDPOINT_ENABLED=true`.
- Sin el feature flag, la ruta responde 404. El código no activa ni despliega el Worker por sí mismo.
- No se configuró el flag ni se ejecutó un despliegue remoto como parte de esta entrega.

**Solicitud**
- `Content-Type: application/json`; cuerpo máximo 4 KiB.
- JSON estricto con exactamente dos campos: `refreshToken` (opaque Base64URL de 256 bits) e `idempotencyKey` (Base64URL de 22 a 128 caracteres). Se rechazan campos adicionales, duplicados y formatos inválidos.
- Encabezados firmados: `X-TTR-Device-Id`, `X-TTR-Timestamp`, `X-TTR-Nonce`, `X-TTR-Request-Id` y `X-TTR-Signature`.
- La firma ECDSA P-256 cubre método, ruta y query exactas, hash del cuerpo raw, timestamp, nonce, request ID y device ID. Por tanto, la clave de idempotencia queda incluida dentro del cuerpo firmado.
- El cliente no envía ni elige la clave pública; se obtiene de `device_key_history` para la instalación y clave ACTIVE.

**Procesamiento**
1. Validar tipo y tamaño del cuerpo y su esquema estricto.
2. Verificar la firma con clave pública registrada y timestamp dentro de ±120 segundos.
3. Reservar nonce y request ID de un solo uso en D1.
4. Aplicar límite de 10 solicitudes por minuto y dispositivo.
5. Ejecutar la rotación transaccional; la respuesta idempotente se cifra con AES-256-GCM y la clave independiente `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`.

**Respuestas**
- Éxito 200: access token, refresh token rotado, tipo Bearer y expiraciones; siempre `Cache-Control: no-store`.
- Errores controlados: 400 cuerpo/encabezados inválidos; 401 credencial, firma, expiración o replay de refresh; 403 dispositivo inactivo; 404 ruta no disponible; 409 replay de request/nonce, conflicto idempotente o solicitud en curso; 429 rate limit; 503 fallo de D1 o configuración.
- `Retry-After` se incluye para 409 en curso, 429 y 503 cuando aplica. No se exponen tokens, detalles SQL ni secretos en errores.

**Verificación automatizada**
- La CI del commit `fcafd81a198692cea1d1cfc50b29e871caae8bd3` completó TypeScript strict check, 71 pruebas y validación de 4 migraciones/32 tablas: SUCCESS.
- Las pruebas HTTP cubren compuerta deshabilitada, content type, JSON duplicado/extra, cuerpo sobredimensionado y ausencia de encabezados firmados.
- Esta CI no equivale a una prueba de integración contra el Worker desplegado ni contra una instancia D1 remota. No se ha autorizado ni realizado despliegue ni migración remota.


### 26.8 Higiene de anti-replay y deduplicación de incidentes

Se reforzó la retención de anti-replay y el control de alertas repetidas:

- Antes de reservar un nonce nuevo, el servicio elimina de `used_nonces` únicamente las filas expiradas del mismo dispositivo. La eliminación y la reserva fallan de forma cerrada si D1 no responde.
- Se añadió `backend/migrations/0005_security_incident_deduplication.sql`, con `dedupe_key` y un índice único parcial para incidentes que usan esa clave.
- El replay de refresh usa una clave estable por familia (`SESSION_REFRESH_REPLAY:<family_id>`). Una familia revocada produce como máximo un incidente HIGH, aunque existan intentos concurrentes de reutilización.
- Los eventos de auditoría se mantienen por intento para conservar trazabilidad; la deduplicación aplica al incidente operativo, no elimina evidencia.
- La migración es aditiva y está en el repositorio; no se ha aplicado a D1 remoto.

**CI del commit `65514212d11f47118b0af48c101ff282c1e31e49`:** TypeScript strict SUCCESS, 71/71 pruebas SUCCESS y validador SQLite SUCCESS para las cinco migraciones y 32 tablas requeridas, incluida la unicidad de la clave de deduplicación.


### 26.9 Prueba de integración SQLite para rotación de sesiones

Se añadió `backend/tests/refresh-rotation-sqlite.test.cjs`. Esta prueba aplica en memoria las cinco migraciones SQL reales del repositorio sobre SQLite y ejecuta directamente los servicios compilados, sin utilizar el fake D1 del resto de las pruebas.

**Hallazgo y corrección**
- La primera ejecución detectó que la actualización de la sesión anterior asignaba `replaced_by_session_id` antes de insertar la generación sucesora. SQLite rechazaba esa secuencia por la clave foránea.
- Se corrigió el orden dentro de la misma transacción: consumir la generación anterior y fijar `rotation_id`; insertar la generación sucesora; enlazar la sesión anterior con la nueva; actualizar la familia; completar la solicitud idempotente.
- El consumo de la generación anterior ahora exige también que cuenta, dispositivo, familia y clave criptográfica sigan activos, y que exista la reserva de rotación PROCESSING. La inserción de la generación nueva vuelve a comprobar estas condiciones.
- Si la inserción falla por una restricción, la transacción SQLite revierte también el consumo anterior; no se devuelve ninguna credencial.

**Cobertura de integración**
1. Aplicación de las cinco migraciones y rotación correcta con dos generaciones contiguas.
2. Reintento con la misma clave idempotente: devuelve exactamente la respuesta cifrada original y no crea otra generación.
3. Fallo forzado de inserción de la generación sucesora: rollback y conservación de la generación anterior como vigente.
4. Dos solicitudes concurrentes con claves diferentes: no quedan dos generaciones activas; la familia se revoca y se registra un único incidente.
5. Reserva anti-replay: limpieza de nonce expirado solo para el dispositivo correspondiente, conservación de nonce aún vigente y rechazo de repetición.

**CI del commit `d95977a3d448bd1c1f5481a1d13aa939e9622d08`:** TypeScript strict SUCCESS; 75/75 pruebas SUCCESS; las cinco migraciones y 32 tablas requeridas validadas. Las cuatro pruebas SQLite nuevas aparecen aprobadas en el log de CI.

**Límite de esta verificación:** es una prueba de integración contra SQLite local usando el esquema real y el adaptador transaccional de prueba; no equivale a una prueba contra Cloudflare D1 remoto ni contra un Worker desplegado. No se ejecutó ninguna migración remota ni despliegue.


### 26.10 Prueba end-to-end del endpoint firmado

Se amplió `refresh-rotation-sqlite.test.cjs` para ejecutar el `fetch` del Worker exportado desde `backend/src/index.ts` contra SQLite migrado, generando una identidad ECDSA P-256 real para el dispositivo de prueba. Esto comprueba también el enrutamiento superior y no solo el handler aislado.

La prueba recorre el contrato completo:
- Firma del cuerpo raw, método, ruta, timestamp, nonce, request ID y device ID.
- Recuperación de la clave pública registrada desde D1/SQLite; el cliente no proporciona la clave de verificación.
- Reserva del nonce y request ID; rate limit por dispositivo.
- Rotación real de la sesión y respuesta HTTP 200 con `Cache-Control: no-store`.
- Reintento con el mismo cuerpo y clave de idempotencia, pero nueva firma/nonce/request ID: respuesta idéntica marcada como replay idempotente.
- Reutilización del refresh anterior con clave idempotente diferente: HTTP 401, revocación de familia e incidente único.

**CI del commit `86fd971e97c0f20a5016c0ed4ecf4342d4d53a77`:** TypeScript strict SUCCESS, 77/77 pruebas SUCCESS y validación de las cinco migraciones/32 tablas SUCCESS. Se añadió también una prueba que rechaza claves JSON duplicadas aunque una de ellas use escapes Unicode, evitando ambigüedades en el parser del cuerpo firmado.

La prueba demuestra el flujo de handler + servicios + SQLite, pero no ejecuta el Worker en Cloudflare ni sustituye una prueba de integración en D1 remoto. El feature flag sigue desactivado y no se ha desplegado el endpoint.


### 26.11 Pruebas de revocación concurrente durante la rotación

Se añadieron pruebas de integración SQLite para cubrir dos carreras de seguridad inmediatamente antes de la transacción atómica de renovación:

- Revocación de la clave pública activa del dispositivo después de reservar la solicitud idempotente y antes de iniciar la rotación.
- Suspensión de la cuenta en ese mismo intervalo.

En ambos escenarios, las condiciones SQL de la transacción impiden consumir la generación anterior, insertar una generación sucesora o devolver credenciales nuevas. La solicitud idempotente queda marcada como fallida y la operación falla cerrada. Estas pruebas complementan la comprobación anterior de revocación de clave entre la verificación ECDSA y la reserva del nonce.

Validación CI del commit `363caef5e7353bdb921cb11fb303216f7f62d774`:
- TypeScript strict check: SUCCESS.
- Suite backend: 83/83 pruebas, 0 fallidas, 0 omitidas.
- Migraciones: 5 validadas; 32 tablas requeridas.
- Restricciones SQL de seguridad verificadas: SUCCESS.

La integración usa SQLite local con las migraciones reales del repositorio y el Worker de prueba; no equivale a una validación de Cloudflare D1 en producción. No se desplegó el Worker ni se aplicaron migraciones remotas. El endpoint de refresh continúa sujeto a su feature flag.



### 26.12 Puerta de seguridad para el registro de dispositivos

La inspección del Worker y del esquema confirma una dependencia que debe resolverse antes de publicar el alta de dispositivos:

- El callback Discord valida actualmente el OAuth, la identidad del proveedor y el rol requerido, pero termina sin crear ni vincular una cuenta TTR.
- No existe todavía una sesión TTR autenticada que permita atribuir una operación de registro a una cuenta interna.
- Por tanto, **no se debe publicar un endpoint de registro que acepte `account_id`, `accountId` ni una identidad equivalente proporcionada por el cliente**. Hacerlo permitiría intentar registrar una instalación en nombre de otra cuenta.
- La ruta de refresh existente ya exige dispositivo y clave activos en D1; un dispositivo PENDING no debe poder autenticarse mediante `authenticateSignedDeviceRequest` ni obtener una sesión.

#### Secuencia obligatoria antes del registro público

1. Completar el vínculo de identidad Discord → cuenta TTR con unicidad por proveedor/subject y transacción atómica. El subject Discord se obtiene exclusivamente de la respuesta verificada del proveedor; nunca del cuerpo del cliente.
2. Establecer un mecanismo de bootstrap de autenticación de un solo uso, de corta duración y vinculado a la transacción OAuth/navegador. No devolver ni persistir tokens Discord.
3. A partir de ese contexto autenticado, emitir un challenge de registro y atribuirlo en servidor a la cuenta TTR. La API no debe confiar en identificadores de cuenta suministrados por el dispositivo.
4. El dispositivo genera su par ECDSA P-256 en Android Keystore y envía únicamente la clave pública JWK. La clave privada nunca sale del dispositivo.
5. Crear el dispositivo en estado PENDING y la clave en estado PENDING. Emitir un challenge aleatorio de 256 bits, almacenar únicamente su SHA-256 y limitar su vigencia a cinco minutos.
6. Exigir una firma ECDSA P-256/SHA-256 sobre un mensaje canónico que vincule, como mínimo, propósito REGISTER, challenge ID y valor, account ID, device ID, thumbprint de la clave y expiración.
7. Consumir el challenge una sola vez y activar dispositivo + clave en una única operación D1 condicional. La transición permitida es PENDING → ACTIVE; expirado, consumido, revocado o cualquier discrepancia falla cerrada.
8. Crear la primera familia de sesión solo después de confirmar que cuenta, dispositivo y clave están ACTIVE. La creación debe estar ligada a la misma cuenta/dispositivo y no aceptar identidad alternativa del cliente.

#### Controles que debe incluir la implementación HTTP

- Rate limit por cuenta autenticada y por IP en emisión y finalización; límites distintos para cada fase.
- Límites estrictos de tamaño y parser JSON sin claves duplicadas ni campos adicionales.
- Idempotencia explícita para reintentos de red, sin reutilizar challenges consumidos ni emitir dos dispositivos/sesiones.
- Restricción de una clave ACTIVE por dispositivo y máximo de dos dispositivos ACTIVE por cuenta, ya reflejado en el esquema.
- Tratamiento explícito de dispositivos PENDING abandonados y limpieza de challenges expirados; no ampliar automáticamente límites ni convertir PENDING en ACTIVE.
- Auditoría sin JWK privada, challenge en claro, firma completa, tokens ni secretos.
- Las rutas nuevas permanecerán no publicadas/no disponibles hasta que identidad TTR, bootstrap y registro estén integrados y probados juntos.

#### Estado de implementación comprobado

En la revisión del commit de trabajo actual:

- `device_key_history` y `device_challenges` existen en la migración `0003_identity_sessions_security.sql`.
- El servicio de autenticación de solicitudes firmadas recupera la clave pública ACTIVE desde D1 y reserva nonce/request ID antes de permitir operaciones protegidas.
- El servicio de sesiones crea una familia inicial solo para una cuenta ACTIVE y un dispositivo ACTIVE.
- El callback Discord todavía no crea cuentas ni sesiones TTR.
- No existe aún un servicio ni endpoint público de registro/activación de dispositivos.

Esta sección fija el orden de implementación y evita abrir una ruta incompleta. No implica que el registro esté implementado, que la migración 0003 esté aplicada a D1 remoto ni que el Worker haya sido desplegado.


### 26.13 Puente seguro entre OAuth del navegador y la aplicación Android

La revisión de `app/build.gradle.kts` confirma que el identificador de aplicación Android es `com.tiktokreader`. El `AndroidManifest.xml` actual no declara un App Link verificado ni un deep link de autenticación. No se debe improvisar un esquema URI personalizado para transportar credenciales: otra aplicación podría intentar registrar el mismo esquema.

Se fija como diseño de integración inicial un **flujo de finalización por polling autenticado y PKCE**, evitando que tokens o códigos de sesión viajen en una URL/deep link.

#### Preparación en la aplicación (diseño; Android aún no modificado)

1. La aplicación genera localmente un secreto aleatorio de polling de 256 bits y un verifier PKCE aleatorio de 256 bits.
2. Calcula el challenge PKCE S256 y envía al Worker únicamente el challenge, nunca el verifier.
3. El Worker crea un intento de login aleatorio con expiración máxima de diez minutos y almacena:
   - hash del secreto de polling;
   - PKCE challenge;
   - estado del intento;
   - timestamps de creación/expiración/consumo;
   - identificador de correlación.
4. El Worker devuelve un identificador público no secreto y la URL de autorización Discord. La aplicación abre esa URL en el navegador del sistema.
5. La aplicación conserva el secreto de polling y el verifier solo en memoria durante el flujo. Si el proceso se pierde, el intento expira y el usuario comienza otro.

#### Callback del navegador

1. Discord redirige exclusivamente al callback HTTPS fijo del Worker.
2. El Worker valida state, cookie de vinculación, issuer, PKCE OAuth, scopes, Discord subject y rol requerido, como en el flujo existente.
3. Tras la verificación, el Worker resuelve o crea la identidad/cuenta TTR mediante una transacción idempotente y vincula el resultado al intento de login que originó ese OAuth.
4. El callback marca el intento como VERIFIED; no entrega tokens TTR, tokens Discord, account ID ni bootstrap code en la URL.
5. Los errores del proveedor o de elegibilidad terminan el intento con un estado genérico seguro; no revelan si una cuenta TTR existe.

#### Finalización desde la aplicación

1. La aplicación consulta un endpoint de polling con el identificador de intento y el secreto de polling original.
2. El Worker verifica el hash del secreto, la expiración, el estado y los límites de polling. El identificador de intento por sí solo nunca autoriza acceso.
3. Cuando el estado sea VERIFIED, la aplicación envía el verifier PKCE. El Worker verifica S256 contra el challenge registrado.
4. El Worker consume el intento atómicamente y emite un bootstrap credential TTR opaco, aleatorio y de un solo uso, ligado a la cuenta autenticada, con TTL máximo de 60 segundos.
5. La respuesta de bootstrap se entrega una sola vez y lleva `Cache-Control: no-store`. La aplicación no lo registra ni lo persiste en almacenamiento general.
6. El bootstrap credential se presenta en el flujo de registro de dispositivo junto con la clave pública Android Keystore y la prueba de posesión. El backend lo consume atómicamente al crear/activar el dispositivo y emitir la primera sesión.
7. No se emite Membership Lease hasta que la primera sesión esté establecida y la política de membresía haya sido evaluada.

#### Reglas de seguridad del intento

- Los intentos son de un solo uso, con expiración absoluta de diez minutos y limpieza de registros vencidos.
- El secreto de polling se almacena como hash SHA-256; nunca se almacena en claro.
- El PKCE verifier nunca se envía al navegador ni a Discord; solo se presenta desde la aplicación al endpoint de finalización.
- El bootstrap credential se almacena como hash y solo puede consumirse una vez; no sustituye una sesión ni puede renovar otra.
- Polling limitado por intento e IP; respuestas uniformes para identificadores inexistentes, secretos incorrectos y estados no revelables.
- Repetir polling antes de VERIFIED puede devolver únicamente estado PENDING; después de consumo no vuelve a entregar el bootstrap.
- Una respuesta perdida después de consumir bootstrap no permite reemitir el mismo secreto. El usuario deberá reiniciar el flujo, salvo que se implemente posteriormente una recuperación idempotente cifrada y vinculada al mismo cliente.
- La asociación OAuth ↔ login attempt se realiza mediante state/transacción del servidor, nunca mediante un account ID enviado por el navegador.
- El callback no debe aceptar return URLs proporcionadas por el cliente.
- No se guarda access token ni refresh token Discord. El subject estable Discord se persiste solo como identidad externa TTR.
- Los límites de cuenta/dispositivo y la comprobación de estado de seguridad se vuelven a validar en la transacción de consumo del bootstrap.

#### Persistencia requerida (pendiente de migración)

La implementación requerirá una tabla de intentos de login con identificador, hash de polling secret, PKCE challenge, referencia a la transacción OAuth, cuenta asociada nullable hasta verificación, estado acotado, expiración, consumo y timestamps. También requerirá una tabla o registro de bootstrap credentials con hash único, account ID, login attempt ID, expiración, consumo y vinculación al dispositivo al consumirse.

La migración será aditiva y se validará con SQLite local/CI. No se aplicará a D1 remoto sin autorización explícita. No se crea aún porque la implementación debe definir en conjunto las transiciones, índices únicos, límites de polling, retención y atomicidad del callback y el consumo.

#### Decisiones de producto que permanecen abiertas

- Formato visible y política de generación del TTR ID, aunque el valor será aleatorio, único y permanente.
- Política inicial del alias público; no se reutilizará automáticamente el nombre de Discord sin una decisión explícita.
- Comportamiento de cuenta nueva frente a cuenta Discord ya vinculada: la identidad Discord existente siempre recupera la misma cuenta; nunca se crea una segunda cuenta silenciosamente.
- UX de cancelación y reintento en Android.

#### Estado

Esto es un contrato de integración documentado, no una función implementada. No se añadió deep link, no se modificó Android, no se creó una migración ni se expuso un endpoint. El flujo actual de OAuth continúa siendo verificación de Discord sin crear cuentas ni sesiones TTR.


### 26.14 Servicio interno de resolución de identidad Discord (implementación aislada)

Se añadió `backend/src/identity/discord-account-service.ts` para convertir una identidad Discord **ya verificada en el servidor** en una cuenta propia de Tik Tok Reader. El servicio todavía no está conectado al callback OAuth ni expuesto como endpoint.

**Contrato y controles**
- La función `resolveOrCreateDiscordAccount` acepta un subject Discord validado por el servidor; rechaza valores vacíos o que no cumplan el formato numérico de Discord.
- No acepta un account ID del cliente, no recibe tokens OAuth y no devuelve ni incluye el subject Discord en el resultado.
- La identidad externa se resuelve por la restricción única `UNIQUE(provider, provider_subject)` de `external_identities`.
- La creación de `accounts`, `external_identities` y la membresía inicial FREE se ejecuta en un único D1 batch. Si una de las inserciones falla, el lote debe revertirse completo: no debe quedar una cuenta huérfana ni una identidad parcialmente vinculada.
- Ante callbacks concurrentes para el mismo subject, la restricción única decide el ganador; la solicitud perdedora vuelve a consultar la identidad comprometida y devuelve la misma cuenta. No genera una segunda cuenta.
- Las identidades desvinculadas no se reasignan silenciosamente. Las cuentas suspendidas, en revisión, pendientes de eliminación o eliminadas no pueden iniciar sesión por esta ruta.
- Las nuevas cuentas reciben un identificador TTR opaco aleatorio de 128 bits y un alias provisional aleatorio con prefijo `Usuario-`. La presentación y edición del alias siguen siendo decisiones de producto pendientes; este valor es solo un valor inicial de base de datos.
- No se añadió migración: el esquema existente ya contiene los campos y restricciones necesarios. No se aplicó ni ejecutó ninguna migración remota.

**Pruebas añadidas**
- Creación atómica de cuenta, identidad Discord y membresía FREE.
- Callback repetido y resolución idempotente.
- Tres callbacks simultáneos para el mismo subject: una sola cuenta.
- Subjects distintos: cuentas distintas.
- Rechazo de cuenta suspendida e identidad previamente desvinculada.
- Rollback de cuenta e identidad si falla la inserción de membresía.
- Rechazo de subjects vacíos/malformados y comprobación de que el resultado no expone el subject Discord.

**Estado y límites**
- Implementación aislada en backend y suite SQLite basada en las cinco migraciones reales.
- El callback OAuth actual continúa siendo solo verificación; todavía no crea ni resuelve cuentas.
- No se crean dispositivos, claves, sesiones TTR, Membership Lease ni bootstrap credentials en esta etapa.
- No se habilitó ningún endpoint, no se desplegó Worker, no se modificó D1 remoto ni Android, y no se tocó `main`.
- **CI backend verificada:** run `48246089285`, commit `b6895e04748bbde95c105065d560a026e8b698d0`: TypeScript strict SUCCESS; 92/92 pruebas SUCCESS (incluidas las nueve pruebas de resolución de identidad Discord); validador SQLite SUCCESS con cinco migraciones y 32 tablas requeridas. La suite confirmó concurrencia de callbacks, idempotencia y rollback ante fallo de membresía.
- Esta CI utiliza SQLite en memoria con las migraciones reales del repositorio; no equivale a una prueba contra Cloudflare D1 remoto ni contra un Worker desplegado. No se ejecutó ninguna migración remota ni despliegue.


### 26.15 Estado interno del puente OAuth nativo y credencial bootstrap (implementación aislada)

Se añadió la migración aditiva `0006_native_login_handoff.sql` y el servicio `backend/src/security/native-login-service.ts`. Esta etapa implementa el estado interno del handoff diseñado en 26.13; todavía no conecta los endpoints públicos ni el callback OAuth.

**Persistencia**
- `native_login_attempts`: intento con polling secret almacenado solo como SHA-256, PKCE challenge, cuenta verificada, expiración de 10 minutos y estados monotónicos PENDING → VERIFIED → CONSUMED, CANCELLED o EXPIRED.
- `native_bootstrap_credentials`: hash único de credencial opaca de 256 bits, una por intento, expiración máxima de 60 segundos y marca de consumo de un solo uso.
- `oauth_transactions.login_attempt_id`: asociación opcional entre la transacción OAuth de Discord y el intento nativo.
- Índices de expiración y restricciones únicas para impedir múltiples credenciales bootstrap por intento.
- Triggers SQLite/D1 para impedir reactivar intentos terminales o modificar los secretos/challenges y datos inmutables de las credenciales.
- Eliminación de cuenta elimina en cascada intentos, credenciales bootstrap y transacciones OAuth vinculadas.

**Servicio interno**
- Crear intento valida polling secret de 256 bits y PKCE S256; persiste únicamente el hash del polling secret.
- Verificación solo puede avanzar un intento PENDING con polling secret correcto, no expirado y cuenta ACTIVE.
- Polling devuelve exclusivamente el estado, nunca account ID ni datos Discord.
- Cancelación requiere el polling secret y solo opera sobre intentos pendientes/verificados.
- Finalización exige polling secret y PKCE verifier correcto; cambia el intento a CONSUMED y crea la credencial bootstrap dentro de un único D1 batch.
- La credencial bootstrap se entrega en claro una sola vez; D1 conserva solo su hash. Su consumo es atómico, de un solo uso y exige que la cuenta siga ACTIVE.
- Las carreras de finalización no pueden crear más de una credencial por intento. Una pérdida de la respuesta bootstrap requiere iniciar un nuevo login; no se recupera ni se almacena el valor en claro.

**Pruebas**
- Creación y expiración de 10 minutos; almacenamiento solo del hash polling.
- Rechazo de secretos/challenges malformados y polling secret incorrecto.
- Verificación y polling de estados.
- PKCE correcto e incorrecto.
- Credencial bootstrap opaca, TTL de 60 segundos y consumo único.
- Cuenta suspendida, intentos expirados y cancelación.
- Finalización concurrente con una sola credencial.
- Eliminación en cascada de intentos, credenciales y OAuth transactions.

**CI verificada**
- Run `48246542265`, commit `67e41188c0c88b9dc4a4b0aa8370afb118758918`: TypeScript strict SUCCESS; 104/104 pruebas SUCCESS; validador de esquema SUCCESS con seis migraciones y 34 tablas requeridas.

**Límites actuales**
- El callback Discord aún no crea/resuelve la cuenta dentro del intento nativo ni marca el intento como VERIFIED.
- Las rutas públicas de inicio nativo, polling, finalización y cancelación todavía no están conectadas.
- El registro del dispositivo con Android Keystore y proof-of-possession sigue siendo la siguiente fase.
- La migración 0006 está versionada y validada localmente por CI; **no se ha aplicado a D1 remoto**.
- No se desplegó Worker, no se modificó Android ni se tocó `main` o Producción.


### 26.16 Integración del callback Discord y endpoints HTTP de login nativo (Staging, sin despliegue)

Esta sección **actualiza el estado operativo descrito en 26.13–26.15**: el servicio de identidad y el servicio de intentos ya están conectados al Worker en el código de la rama, y existen rutas HTTP para el handoff. La implementación permanece sin desplegar.

**Flujo integrado**
1. La app envía `POST /v1/auth/native/start` con un polling secret de 256 bits y el PKCE challenge S256. El Worker crea el intento y devuelve su ID, expiración y URL de autorización del navegador. No devuelve el polling secret ni el verifier.
2. La app abre la URL devuelta en el navegador del sistema. El endpoint Discord start valida que el intento siga PENDING y crea la transacción OAuth asociada al `login_attempt_id`; state y cookie de navegador continúan vinculados como en el OAuth existente.
3. El callback consume la transacción OAuth una sola vez y verifica issuer, cookie, state, PKCE OAuth, scopes, Discord subject y rol requerido.
4. Solo después de comprobar la identidad y el rol, el Worker llama `resolveOrCreateDiscordAccount` con el subject recibido directamente de Discord. La cuenta nueva recibe membresía FREE; una identidad existente resuelve la misma cuenta. El callback marca VERIFIED usando el ID de intento asociado a la transacción consumida, nunca un account ID ni provider subject enviado por Android.
5. La app consulta `POST /v1/auth/native/status` con attempt ID y polling secret. La respuesta solo contiene el estado.
6. La app puede cancelar mediante `POST /v1/auth/native/cancel`; el cambio de estado es terminal y el callback ya no puede verificar el intento.
7. Para finalizar, la app envía `POST /v1/auth/native/finalize` con attempt ID, polling secret y PKCE verifier. El Worker valida S256, consume el intento atómicamente y entrega la credencial bootstrap de un solo uso, TTL 60 segundos, con `Cache-Control: no-store`.

**Rutas y controles HTTP**
- `POST /v1/auth/native/start`: 5 solicitudes/minuto/IP.
- `POST /v1/auth/native/status`: 30 solicitudes/minuto/IP.
- `POST /v1/auth/native/finalize`: 5 solicitudes/minuto/IP.
- `POST /v1/auth/native/cancel`: 10 solicitudes/minuto/IP.
- Las cuatro rutas exigen `APP_ENV=staging`, el hostname Staging exacto, DB y Discord client secret. No responden desde otros hostnames ni entornos.
- Los cuerpos son JSON con máximo 4 KiB, UTF-8 estricto, claves exactas, sin claves duplicadas, sin escapes/backslashes y con tipos/formatos validados. No se aceptan parámetros de query en estas rutas.
- Las respuestas HTTP incluyen `Cache-Control: no-store`, `nosniff`, `no-referrer`, `cross-origin-resource-policy: same-origin` y request ID.
- Los rate limits usan buckets seudonimizados en `oauth_rate_limits`; si falla la comprobación o persistencia del límite, la ruta falla cerrada.
- El callback nunca devuelve ni persiste tokens Discord. Revoca el access token al terminar cuando Discord permite la operación.
- Los errores del callback y de las rutas no incluyen provider subject, account ID, polling secret, PKCE verifier ni credencial bootstrap en mensajes/logs.

**Pruebas de integración Worker**
- Se invocó el entrypoint real `worker.fetch(request, env)` con SQLite en memoria y las seis migraciones del repositorio.
- Discord se simuló mediante respuestas controladas de token exchange, `/users/@me`, consulta del miembro/rol y revocación; esto prueba la integración del Worker y no sustituye una prueba real contra Discord.
- El flujo exitoso cubre creación de intento, OAuth start, cookie de navegador, callback, rol válido, creación única de cuenta/identidad/membresía FREE, polling VERIFIED, finalización PKCE y emisión bootstrap.
- La prueba negativa confirma que un rol incorrecto no crea cuenta ni verifica el intento.
- Se comprueba que el callback OAuth consumido no se puede reproducir y que el access token Discord no aparece en D1 ni en la respuesta final.
- Las pruebas de rutas cubren host/entorno incorrectos, validación estricta de JSON, rate limit, polling secret incorrecto, cancelación y consumo único.

**CI backend verificada**
- Run `48248526748`, commit `609ef59641f5da735fb739e46e9d90370150915c`: TypeScript strict SUCCESS; **114/114 pruebas SUCCESS**; validador SUCCESS con seis migraciones y 34 tablas requeridas.
- Esta ejecución incluye pruebas de SQLite e integración del Worker con Discord simulado. No es una prueba contra Cloudflare D1 remoto, Discord real ni un Worker desplegado.

**Pendiente antes de habilitar autenticación completa**
- El endpoint de consumo bootstrap ligado al registro del dispositivo todavía no está implementado.
- El registro de dispositivo debe exigir clave pública Android Keystore y proof-of-possession, consumir bootstrap atómicamente, crear la primera sesión y solo después permitir la emisión de Membership Lease.
- No hay sesión TTR ni Membership Lease emitidos por este flujo todavía.
- La migración `0006_native_login_handoff.sql` solo está versionada y validada por CI; **no se aplicó a D1 remoto**.
- No se desplegó Worker, no se modificó Android, no se tocó `main` ni Producción.


### 26.17 Preparación del esquema para el registro atómico de dispositivo

Se añadió la migración aditiva `0007_device_registration_atomicity.sql` como preparación de la siguiente etapa. **No significa que el registro de dispositivos ya esté implementado ni que exista una ruta pública para consumir bootstrap.**

**Esquema añadido**
- `device_challenges.bootstrap_credential_id`: vincula cada desafío REGISTER a una credencial bootstrap concreta.
- Índice único parcial: una credencial bootstrap no puede generar múltiples desafíos de registro.
- `device_registration_requests`: reserva de idempotencia por cuenta/challenge, digest de solicitud, estado PROCESSING/COMPLETED/FAILED, referencias a dispositivo/familia y respuesta cifrada temporal.
- Índice de expiración para limpieza de solicitudes.
- Trigger de integridad: no permite marcar una solicitud COMPLETED si no existen el bootstrap consumido, challenge consumido, dispositivo ACTIVE, clave ACTIVE, familia de sesión y sesión inicial. Si la precondición falta, la transacción debe abortar.
- Trigger de inmutabilidad de los datos de identidad/digest de la solicitud.

**Contrato previsto para la siguiente implementación**
1. La app presenta bootstrap credential y JWK público P-256 para obtener un challenge REGISTER de corta duración.
2. La app firma un payload canónico que vincula challenge, thumbprint RFC 7638, plataforma, etiqueta, versión, timestamp e idempotency key.
3. El Worker verifica la firma con la clave pública presentada y compara el challenge ligado a la credencial bootstrap.
4. Una única transacción consumirá bootstrap y challenge, insertará dispositivo y clave ACTIVE, creará familia y primera sesión, y marcará la solicitud COMPLETED.
5. La respuesta con access/refresh tokens se guardará cifrada durante una ventana idempotente de 120 segundos para permitir un retry exacto sin volver a crear dispositivos o sesiones.
6. El límite de dos dispositivos activos y los controles de cuenta/dispositivo se mantienen; no se emite Membership Lease en este paso.

**Estado actual**
- Migración 0007 versionada y validada por CI con SQLite.
- No existe todavía el servicio de proof-of-possession ni los endpoints HTTP de challenge/complete.
- No se aplicó la migración 0007 a D1 remoto.
- No se registró dispositivo, no se creó sesión nueva mediante bootstrap y no se modificó Android.

**CI backend más reciente verificada**
- Run `48249610565`, commit `2d46dd1e21db61dc49b5b3a7f5745bdbe43afc97`: TypeScript strict SUCCESS; **114/114 pruebas SUCCESS**; siete migraciones y 35 tablas requeridas validadas.
- Se corrigió una prueba criptográfica que modificaba el último carácter Base64URL de forma no determinista y se reforzó el decodificador para rechazar representaciones Base64URL no canónicas.
- También se añadió `Retry-After: 60` a las respuestas 429 de las rutas de autenticación nativa y su prueba correspondiente.


### 26.18 Registro inicial de dispositivo y primera sesión (implementación en código, Staging aislado)

Esta etapa implementa el consumo de la credencial bootstrap y el registro inicial de una instalación Android. Los endpoints existen en el código de `login-acceso`, pero siguen restringidos al hostname exacto del Worker Staging y a `APP_ENV=staging`. **No se han desplegado ni se ha aplicado la migración 0007 a D1 remoto.**

**Endpoints**
- `POST /v1/devices/register/challenge`: recibe únicamente la credencial bootstrap. Comprueba que siga sin consumir, que no haya expirado, que la cuenta esté ACTIVE y que no haya alcanzado el máximo de dos dispositivos activos. Crea un challenge REGISTER aleatorio de 256 bits, persiste únicamente su SHA-256 y lo liga a la fila de bootstrap. TTL del challenge: 120 segundos; la expiración efectiva nunca supera el TTL restante de la credencial bootstrap (máximo 60 segundos desde su emisión).
- `POST /v1/devices/register/complete`: recibe bootstrap, challenge, JWK pública P-256, metadatos, timestamp, idempotency key y firma. Rechaza claves que no sean exactamente `kty=EC`, `crv=P-256`, `x`, `y`; no acepta material privado. La cuenta y el bootstrap deben seguir activos.

**Contrato criptográfico**
- Thumbprint conforme a RFC 7638 sobre el JSON canónico `{"crv":"P-256","kty":"EC","x":"...","y":"..."}`.
- ECDSA P-256 con SHA-256. El payload firmado es el JSON estable de un array que contiene, en orden: dominio `TikTokReader device registration v1`, challenge ID, challenge, thumbprint, plataforma, etiqueta, versión de app, timestamp en segundos e idempotency key.
- La firma HTTP se transporta en Base64URL como IEEE-P1363 `r || s` de exactamente 64 bytes. **Al integrar Android, la firma DER que devuelve JCA `SHA256withECDSA` deberá convertirse a P1363 antes de enviarse**; el backend no acepta DER ni firmas de longitud variable.
- Timestamp aceptado dentro de ±120 segundos. Plataforma inicial permitida: ANDROID. Etiqueta de dispositivo: 1–48 caracteres sin controles. Versión: 1–32 caracteres ASCII restringidos.

**Atomicidad y sesión**
- La operación de finalización usa un único D1 batch transaccional: reserva idempotency request PROCESSING, consume bootstrap, consume challenge, inserta device ACTIVE, inserta device_key_history ACTIVE, crea session family, inserta auth session generation 0 y marca la solicitud COMPLETED con la respuesta cifrada.
- La migración 0007 aporta el trigger que impide COMPLETED si faltan bootstrap/challenge consumidos, device y key ACTIVE, familia y primera sesión. El límite de dos dispositivos activos también se impone mediante el trigger de la migración 0003 y se vuelve a comprobar en el servicio.
- Access token opaco de 256 bits: 10 minutos. Refresh: 30 días de inactividad. Vida absoluta de la familia: 90 días. D1 conserva hashes de access/refresh, nunca los valores en claro.
- La respuesta se cifra con AES-256-GCM usando `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`; el AAD vincula familia, solicitud, digest y expiración. La ventana idempotente es de 120 segundos. Misma key y mismo digest recuperan la misma respuesta; mismo key con contenido distinto produce conflicto. No se emite Membership Lease en esta etapa.

**Límites y abuso**
- Rate limit por IP: 5 solicitudes/minuto por endpoint, con `Retry-After`.
- Rate limit adicional por cuenta: máximo 5 registros completados por hora.
- JSON UTF-8 limitado a 8 KiB, claves esperadas exactas, claves duplicadas rechazadas también dentro del JWK, sin escapes/backslashes, query strings rechazadas y `Cache-Control: no-store`.
- Challenge no recuperable si se pierde su respuesta: la fila única por bootstrap impide crear un segundo challenge para esa misma credencial. Se reinicia el login nativo para obtener un bootstrap nuevo; no se almacena el challenge en claro en D1.
- La ruta exige `DEVICE_RATE_LIMIT_PEPPER` y `SESSION_IDEMPOTENCY_ENCRYPTION_KEY`; si faltan, no se habilita. No se agregaron secretos ni se cambiaron valores remotos durante esta etapa.

**Pruebas y CI**
- Se añadieron pruebas SQLite usando las siete migraciones reales y claves ECDSA P-256 generadas para los tests.
- Casos cubiertos: registro correcto y primera sesión, hash de credenciales, idempotencia exacta, firma inválida, challenge alterado, timestamp obsoleto, sustitución de JWK, límite de dos dispositivos, rollback completo ante fallo de inserción de sesión, ciphertext alterado, flujo HTTP Worker completo, host incorrecto y claves JSON duplicadas en raíz/JWK.
- **CI backend verificada:** run `48251579952`, commit `91357c3651ccf89e2a4d1517e2d0d8b370b10ba9`: TypeScript strict SUCCESS; **123/123 pruebas SUCCESS**; validador SQLite SUCCESS con **7 migraciones y 35 tablas requeridas**.
- Las pruebas HTTP llaman al entrypoint `worker.fetch()` con SQLite y claves locales de test. No son pruebas contra Cloudflare D1 remoto, Discord real ni Worker desplegado.

**Estado y pendientes**
- Servicio y rutas están versionados en la rama de trabajo. No se modificaron archivos Android, `main` ni Producción.
- No se desplegó Worker y no se aplicó ninguna migración remota. La migración 0007 permanece solo en código/CI.
- No se ha integrado Android Keystore ni generado allí la clave privada no exportable; tampoco se ha probado Play Integrity ni atestación hardware.
- No existe todavía emisión/renovación/verificación de Membership Lease conectada a esta primera sesión.
- Por tanto, el flujo está implementado y validado en CI local, pero **no está listo para pruebas de usuarios ni habilitado en Staging remoto** hasta revisar la configuración real, aplicar migración y desplegar con autorización, e integrar el cliente Android.


### 26.19 Emisión de Membership Lease ES256 (implementación en código, sin claves operativas)

Se implementó el contrato de emisión de leases y la ruta HTTP de Staging. **La ruta no está desplegada y todavía no puede emitir leases en el Worker remoto**, porque no se han generado/configurado las claves operativas ni se ha aplicado la migración 0008 a D1 remoto.

**Endpoint y autenticación**
- `POST /v1/membership/lease`, solo en el hostname exacto Staging y `APP_ENV=staging`.
- Body exacto `{}`; requiere `Authorization: Bearer <access token>` más encabezados de solicitud firmada del dispositivo.
- Verifica ECDSA P-256 con la clave activa registrada en D1, timestamp ±120 s, nonce/request ID de un solo uso y rate limit de **6 solicitudes por minuto y dispositivo**.
- El access token debe ser válido y pertenecer al mismo dispositivo que firmó la solicitud. Si la cuenta, dispositivo, clave o familia de sesión están revocados, no emite lease.

**Resolución de membresía y permisos**
- La fuente de verdad es D1; el cliente no envía ni elige el plan.
- Solo se consideran membresías ACTIVE dentro de su ventana de validez. Precedencia cuando existen varias: FULL, GUEST, CUSTOM y FREE.
- GUEST requiere relación ACTIVE con un anfitrión que conserve membresía FULL ACTIVE. La expiración del lease queda limitada también por la vigencia FULL del anfitrión.
- CUSTOM parte de los permisos FREE y aplica únicamente los valores booleanos explícitos de `membership_permissions` para la versión de política activa. Los permisos desconocidos se ignoran.
- ADMIN no se convierte en membresía ni se incluye como privilegio offline en el lease.
- El catálogo canónico tiene digest `_b9H68pVqQq5C83Y0NYlpv-vkfOqBI4ep9-goGja8U8`; la migración 0008 siembra policy version 1. El servicio falla cerrado si el digest de D1 no coincide con el catálogo del código.

**Contrato firmado**
- JWS compacto con header `alg=ES256`, `typ=JWT` y `kid`; ECDSA P-256/SHA-256, firma Base64URL IEEE-P1363 de 64 bytes.
- Claims: issuer, subject TTR, device ID, thumbprint de la clave del dispositivo, plan, permisos, issuedAt, expiresAt, absoluteSessionExpiresAt, policyVersion, leaseId y signingKeyId.
- Duración máxima 24 horas, adicionalmente limitada por expiración idle y absoluta de la sesión, vigencia de membresía, vigencia FULL del anfitrión GUEST y vigencia del signing key.
- Antes de emitir, el backend verifica que la clave privada Worker corresponde a la clave pública del registro: firma el JWS y verifica la firma resultante con esa clave pública.
- Se persiste únicamente el digest del JWS en `lease_issuance_records`, ligado a cuenta, dispositivo, sesión, membresía, policy version, signing key y thumbprint. No se guarda el lease en claro.

**Confianza y rotación de claves**
- Root signing key P-256 permanece offline. Su clave pública se configura como `LEASE_ROOT_PUBLIC_KEY_JWK` y se incorporará como raíz de confianza en Android.
- El Worker utiliza `LEASE_SIGNING_PRIVATE_KEY_PEM` (PKCS#8 PEM) y `LEASE_SIGNING_KEY_ID`. La clave privada raíz no se carga en Worker, GitHub Actions ni APK.
- El registro `signing_key_registry` contiene solo clave pública, environment, kid, algoritmo ES256, estado, vigencia y root signature.
- Root signature cubre el array JSON canónico `["TikTokReader signing key registry v1", environment, kid, "ES256", canonicalPublicJwkJson, valid_from, valid_until]`; se verifica como ECDSA P-256/SHA-256 P1363.
- Solo una clave ACTIVE por environment. Metadatos públicos son inmutables; estados solo avanzan ACTIVE → RETIRING → REVOKED (ACTIVE también puede pasar directamente a REVOKED). No se permite reactivar una clave retirada/revocada.
- Los permisos CUSTOM solo se pueden insertar con policy version ACTIVE y actualizar al crear una versión superior ACTIVE; no se permite borrar el historial de permisos.
- La migración 0008 incorpora triggers que verifican en el momento de insertar el lease: cuenta/dispositivo/clave/sesión activos, expiraciones, membresía vigente, relación FULL del anfitrión GUEST, policy version activa y signing key activa del environment correcto. Los registros de emisión son inmutables y no se borran.

**Pruebas y CI**
- Pruebas SQLite cubren digest canónico, JWS ES256 verificable, binding cuenta/dispositivo/clave/sesión, permisos FREE/FULL/GUEST/CUSTOM, expiración de membresía y anfitrión, límites idle/absoluto, root signature inválida, private/public mismatch, thumbprint incorrecto, endpoint Worker autenticado y restricciones de inmutabilidad/rotación.
- **CI backend verificada (validación global más reciente):** run `48255196790`, commit `1c65116d2fc6d13806ed747b33eb7e9f7807a65d`: TypeScript strict SUCCESS; **140/140 pruebas SUCCESS**; validador SQLite SUCCESS con **8 migraciones y 35 tablas requeridas**. Incluye cuatro pruebas de integración SQLite para inventario de dispositivos, revocación de otro dispositivo propio, aislamiento entre cuentas y endpoints cerrados por defecto.
- Las pruebas usan SQLite efímero y claves P-256 generadas solo para tests. No son pruebas con claves operativas, Cloudflare D1 remoto ni Worker desplegado.

**Pendientes antes de pruebas con usuarios**
- Generar offline la raíz de confianza y la clave operativa de Staging; insertar en D1 remoto el registro público firmado por la raíz; cargar solo la clave privada operativa en Cloudflare Worker Secrets y configurar los valores públicos correspondientes.
- Aplicar la migración 0008 a D1 Staging y desplegar el Worker únicamente con autorización expresa.
- Implementar distribución/actualización del registro público de claves y verificación ES256 en Android, incluyendo binding del thumbprint y anti-rollback de policy version.
- Integrar Android Keystore no exportable, almacenamiento seguro del lease y comportamiento online/offline. No se modificó Android en esta fase.
- No se ha emitido un lease real ni se ha habilitado el endpoint remoto. Membership Lease sigue siendo código validado por CI, no una función operativa disponible para usuarios.

### 26.20 Herramientas offline para raíz y clave operativa ES256

Se añadieron dos scripts de generación local:
- `backend/scripts/generate-lease-root.mjs`: genera raíz P-256 y guarda clave privada PKCS#8 con permisos POSIX 0600 en directorio 0700; exporta JWK público y fingerprint SHA-256.
- `backend/scripts/generate-lease-signing-key.mjs`: carga la raíz privada offline, genera clave operativa P-256, firma el registro público con la raíz y genera SQL para insertar exclusivamente los metadatos públicos en `signing_key_registry`. Produce el PEM privado operativo por separado para cargarlo manualmente en el Secret del Worker del entorno correspondiente.
- Ambos scripts escriben con modo exclusivo para no sobrescribir artefactos existentes. El directorio `secure-output/` está excluido de Git. La salida de consola no imprime material privado.
- La clave raíz privada no se debe subir a GitHub, Cloudflare ni al APK. La clave privada operativa tampoco se incluye en SQL, APK, repositorio o logs. Staging y Producción deben usar pares separados.

**Corrección validada:** el generador operativo ahora distingue correctamente entre un `KeyObject` público ya generado y una clave privada de la que debe derivar la pública. Antes, intentaba pasar la clave pública a `createPublicKey()` y fallaba en Node.js. La prueba de regresión genera ambas claves, valida permisos de archivo, inserta el SQL en SQLite y verifica criptográficamente la firma de raíz y el par operativo.

**CI backend verificada:** run `48254345428`, commit `f23d2a75b6e108207bc5c17bef81aa7ca07f45d1`: TypeScript strict SUCCESS; **136/136 pruebas SUCCESS**; 8 migraciones y 35 tablas requeridas validadas. La prueba de generación de claves que había fallado en el run `48253764512` ahora pasa.

**Estado operativo:** no se han generado claves reales, no se ha insertado SQL en Cloudflare D1, no se han cargado Secrets, no se ha aplicado la migración 0008 en remoto ni se ha desplegado Worker. Los endpoints permanecen protegidos por sus feature flags y guardas de Staging.

### 26.21 Inventario y revocación autenticada de dispositivos

Se implementó `backend/src/security/device-management-route.ts`, integrado al Worker mediante:
- `GET /v1/devices`: devuelve únicamente los dispositivos de la cuenta asociada al access token y al dispositivo firmante. La respuesta incluye ID, plataforma, etiqueta, versión, fechas de vinculación/última actividad, estado y fecha de revocación; nunca expone JWK ni secretos.
- `POST /v1/devices/{deviceId}/revoke`: requiere access token válido y firma ECDSA P-256 del dispositivo activo, con timestamp, nonce de un solo uso y request ID. El dispositivo objetivo debe pertenecer a la misma cuenta; el cliente no proporciona account ID.
- La revocación actualiza en un único D1 batch el dispositivo, todas sus claves históricas, familias de sesión, generaciones de sesión y Membership Leases emitidos. Registra evento de auditoría `DEVICE_REVOKED` con motivo `USER_REQUEST`. También permite revocar dispositivos en estado suspendido o pendiente; repetir la revocación de uno ya revocado es idempotente.
- El endpoint está restringido al hostname exacto y `APP_ENV=staging`; requiere `DEVICE_MANAGEMENT_ENDPOINT_ENABLED=true`, apagado por defecto. Usa rate limit por dispositivo después de validar firma y reservar nonce.
- La revocación invalida credenciales y leases al volver a contactar con el servidor; un dispositivo desconectado no puede recibir una revocación remota instantánea. La ventana offline máxima de un lease sigue siendo de 24 horas, limitada además por sesión, membresía y clave.

**CI backend verificada:** run `48255196790`, commit `1c65116d2fc6d13806ed747b33eb7e9f7807a65d`: TypeScript strict SUCCESS; **140/140 pruebas SUCCESS**; 8 migraciones y 35 tablas requeridas validadas. Las pruebas usan SQLite real y claves ECDSA P-256 generadas durante el test.

**Estado operativo:** el indicador `DEVICE_MANAGEMENT_ENDPOINT_ENABLED` permanece ausente/desactivado en Staging. No se desplegó el Worker ni se aplicaron migraciones remotas. No se modificaron archivos Android ni `main`.

### 26.22 Rotación de clave criptográfica del dispositivo (K1 → K2)

Se implementó el flujo backend de rotación de clave para una instalación ya registrada. La rotación conserva el mismo device_id y no crea otro dispositivo ni consume un cupo adicional.

**Endpoints de Staging**
- POST /v1/devices/key-rotation/challenge: requiere access token válido y una solicitud firmada con la clave actualmente activa. Emite un reto aleatorio de 256 bits, almacenando solo su SHA-256. El reto está ligado a cuenta y dispositivo, expira en 120 segundos y solo puede consumirse una vez.
- POST /v1/devices/key-rotation/complete: requiere sesión del mismo dispositivo y firma de la solicitud con la clave activa. El cuerpo contiene el reto, la nueva JWK pública P-256, timestamp, idempotency key y prueba de posesión firmada por la nueva clave.

**Doble prueba de posesión y vinculación**
- K1 autentica la solicitud HTTP y debe seguir siendo la clave activa al confirmar la transacción.
- K2 firma el payload canónico ["TikTokReader device key rotation v1", device_id, challenge_id, challenge, new_key_thumbprint, timestamp, idempotency_key].
- La clave pública nueva debe ser una JWK EC P-256 exacta, sin material privado, con coordenadas Base64URL canónicas de 32 bytes. El thumbprint SHA-256 se calcula en servidor.
- Se rechaza K2 si coincide con K1, si la firma es inválida, si el reto expiró o ya se consumió, si cambió la cuenta/dispositivo o si la clave activa ya no coincide con K1.

**Atomicidad, historial e idempotencia**
- La migración 0009_device_key_rotation_atomicity.sql incorpora device_key_rotation_requests, restricciones de transición, inmutabilidad de identidad del request y un índice que permite solo un reto KEY_ROTATION pendiente por dispositivo.
- Un único D1 batch registra la solicitud, consume el reto, marca K1 como REPLACED, inserta K2 como ACTIVE, actualiza el thumbprint/JWK vigente del dispositivo, revoca los Membership Leases ligados a la clave anterior y registra DEVICE_KEY_ROTATED en auditoría.
- El índice único de una sola clave activa por dispositivo impide estados con dos claves vigentes. Si cualquier operación falla, el batch se revierte.
- La idempotencia se vincula a cuenta, dispositivo, hash de idempotency key y digest de los datos de rotación. Tras perder la respuesta, el cliente puede repetir el mismo cuerpo con K2 ya activa y un nonce/request ID HTTP nuevos; el backend devuelve el resultado original sin crear otra clave ni otro evento de rotación.
- El cliente debe persistir K2 en Android Keystore antes de enviar la confirmación, conservar K1 hasta recibir respuesta o poder reintentar con K2, y eliminar K1 después de confirmar. Esta integración Android todavía no se ha implementado.

**Controles y pruebas**
- Rutas cerradas por defecto. Requieren hostname exacto de Staging, APP_ENV=staging y DEVICE_KEY_ROTATION_ENDPOINT_ENABLED=true; el flag no está habilitado.
- Ambas rutas exigen ECDSA P-256, access token del mismo dispositivo, timestamp ±120 segundos, nonce/request ID de un solo uso y rate limit por dispositivo.
- CI backend: run 48256467405, commit 684c892af169351eeed21cd35eb6b3eb2b307f53: TypeScript strict SUCCESS; 144/144 pruebas SUCCESS; validador SQLite confirmó 9 migraciones y 35 tablas requeridas, con comprobaciones de constraints aprobadas.
- Las pruebas de rotación usan SQLite efímero y claves P-256 generadas en tests. No son pruebas contra Cloudflare D1 remoto ni contra un Worker desplegado.

**Estado operativo y pendientes**
- No se aplicó la migración 0009 a D1 remoto, no se desplegó Worker y no se activó el feature flag.
- No se modificó Android ni main. El flujo está implementado y validado en CI, pero todavía no está disponible para dispositivos reales.
- Antes de habilitarlo: integrar generación/persistencia K2 en Android Keystore, confirmar almacenamiento durable de K2 antes del envío, ejecutar pruebas de caída/reintento en cliente real y revisar el comportamiento con el Worker Staging desplegado bajo autorización expresa.


### 26.23 Integridad del ciclo de recuperación (migración de esquema)

Se añadió `0010_recovery_lifecycle_integrity.sql` como endurecimiento de base de datos. Esta entrega es **solo de esquema**: no activa endpoints de recuperación ni permite todavía recuperar una cuenta desde la aplicación.

**Controles añadidos**
- `account_recovery_events` conserva un historial append-only de creación y cambios de estado. La tabla no depende de una FK hacia la fila mutable de recuperación para que la evidencia pueda sobrevivir a la eliminación de datos operativos de la cuenta; el identificador de recuperación es seudónimo y no contiene credenciales.
- Una recuperación nueva debe comenzar en `REQUESTED`. Los cambios posteriores se restringen a transiciones explícitas; los estados terminales no pueden reabrirse.
- `PENDING_WAIT` exige una fecha `wait_until` al menos 24 horas posterior a `requested_at`, y no puede iniciarse para una cuenta que no esté `ACTIVE`. El servicio futuro también deberá comprobar el reloj del servidor al aprobar o completar; la restricción de esquema por sí sola no sustituye esa validación.
- Una vez fijada, la fecha de espera no puede ampliarse, acortarse ni borrarse. La identidad de la recuperación y el dispositivo perdido tampoco pueden sustituirse durante el proceso.
- Los códigos de recuperación incorporan `verifier_key_version` para permitir rotación controlada del secreto HMAC sin almacenar el código en claro. Hash, cuenta, fecha de creación y versión del verificador son inmutables; el uso y la invalidación solo pueden avanzar.
- La migración conserva la posibilidad de eliminación/cascada de los datos operativos de una cuenta; los eventos de recuperación permanecen como evidencia mínima seudónima.

**Pendiente de implementación**
- Servicio y endpoints autenticados para iniciar, consultar y cancelar recuperación.
- Verificación Discord de la identidad ya vinculada o validación de un código TTR; ningún código evita la espera de 24 horas.
- Suspensión del dispositivo perdido, revocación de sesiones y leases, registro del nuevo dispositivo como `PENDING_RECOVERY`, y finalización atómica después del plazo.
- Generación y regeneración de 10 códigos aleatorios de 128 bits, presentación una sola vez, HMAC con versión de clave, uso único, rate limit y notificaciones de seguridad.
- Pruebas SQLite de todas las transiciones, carrera entre cancelación y finalización, abuso, reloj, rollback y conservación de auditoría.

**Estado operativo:** la migración 0010 está versionada en `login-acceso`; no se ha aplicado a D1 remoto, no se ha desplegado Worker, no se han habilitado endpoints y no se han modificado archivos Android ni `main`. No considerar la recuperación funcional hasta implementar el servicio, rutas y pruebas.
