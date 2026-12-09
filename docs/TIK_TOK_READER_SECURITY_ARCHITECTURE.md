# Tik Tok Reader — Arquitectura de seguridad, identidad y membresías

> Estado: diseño aprobado en 48 revisiones; documento de trabajo para la rama `login-acceso`.
> Repositorio: `avambella-dev/Tik-Tok-Reader`.
> Rama de trabajo: `login-acceso`.
> Alcance: identidad TTR, autenticación, membresías, invitados, dispositivos, seguridad backend, administración, privacidad, continuidad y protección de los sistemas existentes.

## 1. Principios obligatorios

1. La autoridad de identidad, membresías y permisos reside en el backend; Android nunca puede concederse Full a sí mismo.
2. La seguridad/membresías es una capa aislada de los motores LIVE.
3. Una caída del backend, Discord, Ko-fi o GitHub no debe desconectar LIVE ni detener comentarios, Piper, regalos, likes o estadísticas locales.
4. La aplicación Free y las funciones gratuitas deben seguir funcionando sin autenticación.
5. No se consulta el backend por cada comentario, regalo o like. La autorización se valida al iniciar sesión, activar funciones protegidas y renovar el lease.
6. No se guardan secretos del backend, tokens de proveedor ni claves privadas en el APK o en GitHub.
7. Toda operación protegida se vuelve a validar en el servidor.
8. No existe seguridad absoluta frente a ingeniería inversa; la defensa efectiva es la validación server-side y la limitación de impacto.
9. Los cambios se desarrollan en esta rama; `main` y las publicaciones de Android quedan fuera del alcance.
10. Ninguna fase se considera terminada sin pruebas y revisión de regresión LIVE.

## 2. Arquitectura lógica

### Componentes

- **Android Tik Tok Reader:** interfaz, autenticación de usuario, almacenamiento seguro de credenciales de dispositivo, caché firmada de permisos y funcionamiento LIVE local.
- **Membership API (Cloudflare Workers):** API pública autenticada; aplica políticas de cuentas, membresías, dispositivos, invitaciones y permisos.
- **D1:** cuentas TTR, vínculos de identidad, membresías, dispositivos, invitaciones, relaciones Guest, recuperación y referencias de auditoría.
- **Durable Objects:** exclusión mutua y operaciones atómicas sensibles (nonces, invitaciones, límites globales y contadores de reemplazo).
- **Cloudflare Secrets:** secretos Discord/Ko-fi, claves de firma y credenciales de servicio.
- **Discord:** proveedor inicial de identidad y fuente inicial para comprobar roles de membresía.
- **Ko-fi:** proveedor futuro, desacoplado mediante `MembershipProvider` y webhooks autenticados.
- **Admin Panel:** aplicación web separada de Android, con autenticación reforzada y privilegios administrativos.
- **GitHub:** código, migraciones, workflows y documentación; nunca secretos de producción.

### Separación de confianza

La aplicación Android y cualquier cliente son no confiables. Los proveedores externos se validan en el backend. Los servicios internos tienen identidad y permisos mínimos. La API administrativa no comparte superficie ni privilegios con la API pública. El backend no recibe ni almacena contenido LIVE, cookies TikTok ni tokens de sesión TikTok.

## 3. Identidad TTR y cuentas

- Cada cuenta recibe un **Tik Tok Reader ID (TTR ID)** único, permanente, generado por el backend y no editable.
- El TTR ID no es contraseña, token ni mecanismo de acceso.
- El Discord User ID permanece privado y no se muestra en búsquedas.
- Cada cuenta tiene un alias público independiente del nombre de Discord.
- La búsqueda por TTR ID es opt-in. Si el usuario desactiva visibilidad, no aparece en búsquedas.
- Para un ID inexistente o no visible, la respuesta no debe revelar cuál de las dos condiciones se cumple.
- Los resultados de búsqueda muestran únicamente alias público, TTR ID y disponibilidad de invitación.
- Límites adaptativos y auditoría protegen búsquedas e invitaciones contra enumeración y abuso.

## 4. Planes y permisos

Perfiles previstos: `FREE`, `FULL`, `GUEST` y extensibilidad futura `CUSTOM`.

| Función | FREE | FULL | GUEST |
|---|---:|---:|---:|
| Home | Sí | Sí | Sí |
| Conexión TikTok LIVE | Sí | Sí | Sí |
| Lectura de comentarios | Sí | Sí | Sí |
| Edge-TTS / Piper | Sí | Sí | Sí |
| Panel y estadísticas | Sí | Sí | Sí |
| TTS TikFinity / TikTok | No | Sí | Sí |
| Historial | No | Sí | Sí |
| DJ Music | No | Sí | Sí |
| Automatizaciones | No | Sí | Sí |

- Permisos granulares por función; no depender solamente del nombre del plan.
- La configuración remota firmada puede activar/desactivar capacidades ya soportadas por la APK; no puede instalar funciones nuevas ni otorgar Full por sí misma.
- La autoridad final para cualquier operación protegida es el backend.
- Las funciones gratuitas no deben depender de una respuesta positiva del backend.

## 5. Discord OAuth y proveedor de membresía

- Flujo previsto: OAuth 2.0 Authorization Code con PKCE, `state` de un solo uso y Chrome Custom Tabs.
- Redirección Android mediante App Links verificados con `assetlinks.json`.
- El código OAuth se intercambia en el backend; Client Secret y bot token solo en Cloudflare Secrets.
- No almacenar contraseñas de Discord.
- Discord es el proveedor inicial de identidad y autorización de membresía.
- La comprobación de roles se realiza desde el backend. **Pendiente técnico de implementación:** elegir y probar el mecanismo exacto: OAuth scope `identify guilds.members.read` con endpoint de miembro, o bot token server-side con endpoint de miembros del servidor. No poner bot token en Android.
- La capa de membresías usa interfaz `MembershipProvider`; Discord se implementa primero y Ko-fi puede añadirse sin cambiar TTR ID, Guest, dispositivos ni permisos internos.
- Ko-fi futuro: validar autenticidad de webhooks, idempotencia, orden de eventos, renovaciones, cancelaciones y reembolsos. Un evento no autenticado no modifica membresías.

## 6. Invitaciones y cuentas Guest

- Una cuenta FULL vigente puede invitar a una persona como GUEST; el invitado no puede invitar.
- Invitación dentro de la app, expira a las **24 horas**, y el destinatario debe autenticarse con Discord y aceptar o rechazar expresamente.
- Una invitación pendiente por principal; una relación Guest activa por principal; cada persona puede tener una relación Guest activa.
- No auto-invitación, duplicados, reutilización ni invitaciones desde membresía no vigente.
- Primera invitación, aceptación inicial, expiración o cancelación pendiente no consumen reemplazos.
- Eliminar un Guest activo para sustituirlo consume un reemplazo. Máximo **4 reemplazos por período de membresía pagada**.
- La renovación de un nuevo período pagado restablece el contador a cuatro. Reinstalar, iniciar sesión o cambiar teléfono no lo restablece.
- Operaciones atómicas server-side. Mantener historial de reemplazos.
- Guest hereda permisos FULL, pero depende de la membresía del principal.
- Si el principal pierde membresía, Guest queda suspendido. Si la recupera, debe confirmar expresamente la recuperación del mismo invitado; no reactivación automática.
- Si el principal elimina su cuenta, el Guest pierde acceso inmediatamente y la relación queda suspendida durante los 30 días de eliminación. Si el principal cancela la eliminación y sigue FULL, puede recuperar el mismo invitado con confirmación sin consumir reemplazo.
- Estados de invitación: `AVAILABLE`, `PENDING`, `ACCEPTED`, `EXPIRED`, `CANCELLED`, `REVOKED`, `SUSPENDED`.
- Notificaciones internas persistidas para invitaciones, respuestas, expiración, vencimiento, dispositivos y cambios de acceso.

## 7. Dispositivos y sesiones

- Máximo **2 dispositivos por cuenta** para FREE, FULL y GUEST.
- Reinstalar no reinicia el límite. Revocar desde servidor libera espacio.
- La app lista dispositivos, identifica el actual, muestra fecha de vínculo y última actividad, y permite revocar.
- Android Keystore mantiene claves no exportables; el servidor registra la clave pública.
- Solicitudes protegidas incluyen firma, nonce/challenge, timestamp e identificador único; el backend verifica vínculo y evita replay.
- Access tokens de corta duración y refresh tokens rotatorios vinculados al dispositivo.
- Revocar el dispositivo actual cierra la sesión TTR, elimina credenciales protegidas locales y requiere autenticación de nuevo. Los demás dispositivos continúan.
- La revocación de sesión TTR no debe detener LIVE automáticamente si la conexión local puede continuar de forma segura.
- Play Integrity puede aportar señales adicionales, nunca ser la única defensa.

## 8. Membership Lease y modo offline

- Lease firmado por backend: TTR ID, plan, permisos, device ID, emisión, expiración y versión de política.
- Duración offline máxima: **24 horas**.
- Renovación automática al recuperar conexión.
- Una revocación se aplica al recibirla. Un dispositivo completamente offline no puede conocer una revocación inmediata; al reconectar sincroniza y al expirar el lease pierde acceso protegido.
- Proteger contra manipulación del reloj mediante marcas de tiempo del servidor y referencia monotónica local.
- Si vence el lease sin conexión: funciones protegidas suspendidas; FREE y LIVE continúan.
- Caída Cloudflare/Discord/GitHub: no autenticación nueva, invitaciones ni cambios administrativos; se conserva la última configuración válida firmada y no se restauran permisos revocados.

## 9. Ventanas de gracia y sincronización de proveedores

- Demora técnica normal: hasta **24 horas** conservando temporalmente el último estado FULL verificado.
- Interrupción confirmada del proveedor/verificación: hasta **72 horas**.
- Los plazos no permiten aceptar pagos no confirmados ni revivir una revocación confirmada por fraude, reembolso o cancelación.
- Estos plazos de continuidad de proveedor no amplían el lease offline firmado de 24 horas.
- Eventos Discord/Ko-fi con identificador único, idempotencia y reconciliación de eventos fuera de orden.
- Rechazar eventos antiguos que intenten restaurar permisos revocados.
- Verificación periódica de membresías, alertas de discrepancias y auditoría de correcciones.

## 10. Recuperación y eliminación de cuenta

- Códigos de recuperación TTR de un solo uso para FREE, FULL y GUEST; se muestran una sola vez, se guardan offline y el backend conserva solo hashes.
- El código recupera la cuenta TTR; **no** cambia automáticamente la identidad Discord vinculada ni concede FULL.
- Cambiar Discord requiere verificación de identidad independiente, período de seguridad, notificaciones y auditoría. Soporte no puede cambiar identidad por simple solicitud.
- Regenerar códigos invalida los anteriores.
- Cuenta Discord comprometida: usar recuperación oficial Discord; desde TTR se pueden revocar sesiones/dispositivos y suspender operaciones protegidas.
- Eliminación: estado `PENDING_DELETION` por **30 días**. Revocar sesiones y dispositivos al iniciar; permitir cancelar durante el plazo con verificación. Después borrar datos personales salvo retenciones justificadas.
- Relaciones Guest se suspenden/reconcilian según la regla del principal.

## 11. Privacidad, datos y retención

- TLS en tránsito; cifrado en reposo y cifrado adicional de campos sensibles cuando corresponda.
- D1: cuentas, identidades, membresías, dispositivos y relaciones Guest.
- Durable Objects: invitaciones, límites, nonces y operaciones atómicas.
- Cloudflare Secrets: secretos backend. No almacenar tokens activos ni contraseñas en backups.
- No guardar cookies TikTok, credenciales TikTok ni contenido LIVE en el backend de membresías.
- Nunca registrar tokens, contraseñas, secretos, códigos de recuperación ni claves privadas.
- Retención acordada:
  - registros de autenticación: 90 días;
  - eventos de seguridad: 12 meses;
  - auditoría administrativa: 12 meses;
  - invitaciones expiradas/canceladas: 30 días;
  - eventos de recuperación: 12 meses.
- Minimizar y anonimizar cuando corresponda.
- Exportación y solicitudes de privacidad mediante canal definido.
- Políticas públicas de privacidad, condiciones de uso y membresías, proveedores y notificación de incidentes según obligaciones legales.

## 12. Backups y continuidad de datos

- Backups de D1, Durable Objects cuando aplique, configuración JSON, delegaciones/roles y auditoría.
- Tres niveles: copia principal, copia cifrada independiente fuera del almacenamiento operativo e historial versionado.
- Retención propuesta: críticos horarios 7 días, diarios 30 días, semanales 8 semanas, mensuales 6 meses y configuración en cada cambio.
- Hash e integridad, detección de copias incompletas, restauración de prueba y alertas.
- Restaurar primero en entorno aislado y reconciliar revocaciones antes de producción.
- Objetivos: **RPO 1 hora, RTO 4 horas**.
- No respaldar claves privadas Android ni tokens activos.
- Respaldos locales de estadísticas/tops/historial controlados por el usuario, cifrados y sin puerta trasera administrativa; confirmar antes de sobrescribir y evitar restauraciones antiguas que destruyan datos recientes.

## 13. Seguridad de API e infraestructura

- WAF, firewall restrictivo, rate limiting por endpoint, protección anti-automatización y límites de tamaño/CPU/tiempo.
- Separación de API pública y administrativa.
- Consultas parametrizadas, validación estricta, transacciones atómicas, control de concurrencia y restricción de acceso directo a DB.
- Durable Objects para límites globales y operaciones críticas.
- TLS y autenticación entre servicios; identidad por servicio, privilegios mínimos y protección replay.
- Monitoreo de disponibilidad, errores y tráfico anormal; alertas y procedimientos de aislamiento.
- Niveles de abuso: bajo (registro/límites estrictos), medio (suspender temporalmente operaciones protegidas y re-verificar), alto (bloquear operaciones protegidas y revisión Team). Un dispositivo sospechoso no bloquea automáticamente toda la cuenta.
- Ante ataque: se pueden suspender operaciones protegidas, manteniendo LIVE y funciones gratuitas siempre que sea seguro.

## 14. Integridad de APK y actualizaciones

- R8/ofuscación, quitar debug en producción, firma oficial, identidad de paquete, versión mínima y detección de modificaciones.
- Root, emulador, depuración e instrumentación son señales de riesgo, no prueba aislada.
- Validar toda operación protegida server-side; modificar UI/plan local no concede privilegios.
- Actualizaciones autenticadas: firma del publicador, certificado, hash, metadatos, compatibilidad, versión monotónica y protección anti-rollback. SHA-256 por sí solo no autentica al publicador.
- Configuración remota firmada, versionada y validada; rotación de claves y rechazo de rollback. Nunca concede Full.
- Despliegue progresivo: grupo interno, validación, ampliación, observación y detención/rollback seguro.
- Rollback nunca restaura membresías revocadas, invitados eliminados ni privilegios retirados.
- Funciones experimentales desactivadas por defecto, habilitadas gradualmente y con kill switch que no detenga LIVE.

## 15. Panel administrativo y roles

Panel web separado de Android, con segundo factor obligatorio, sesiones cortas, revocación remota, protección CSRF/XSS, credenciales no persistidas en navegador y confirmación de operaciones críticas.

Roles:
- `OWNER`: control total; identidad TTR permanente y exclusiva.
- `SECURITY_ADMIN`: seguridad e incidentes; puede suspender por seguridad, no conceder FULL.
- `ADMIN`: gestión operativa, sin autoelevación.
- `SUPPORT`: tickets y diagnóstico, sin conceder membresías ni cambiar identidad.
- `AUDITOR`: lectura de registros, sin modificación.

Reglas:
- Nadie eleva sus propios privilegios ni borra/modifica auditoría.
- FULL procede solo de la fuente de membresía autorizada.
- Cambios administrativos sensibles requieren doble aprobación independiente.
- OWNER puede ejecutar contención urgente sin segunda aprobación; debe quedar auditada.
- Admin Safe Mode puede activarlo OWNER y SECURITY_ADMIN expresamente autorizado; alertas automáticas solo aplican restricciones limitadas. Solo OWNER desactiva el modo completo y recupera privilegios críticos.
- Admin Safe Mode suspende cambios administrativos y sesiones sospechosas, ofrece vistas de solo lectura autorizadas y preserva auditoría; no apaga Android/LIVE.

## 16. OWNER y recuperación física

- OWNER tiene TTR ID permanente y no eliminable por herramientas normales.
- Dos llaves FIDO2: principal y respaldo, guardadas separadamente; requeridas para cambios críticos.
- Llave de recuperación independiente de Discord/teléfono/códigos normales y guardada fuera del teléfono principal.
- Si pierde teléfono y ambas llaves: `OWNER_RECOVERY_MODE`, suspensión de cambios críticos, verificación de identidad independiente, período de seguridad, notificaciones y auditoría. Registrar llaves nuevas antes de restablecer privilegios.
- Team/support no puede apropiarse de OWNER ni aprobar por sí solo su recuperación.

## 17. Soporte y divulgación responsable

- Tickets privados Discord iniciados desde la app; identidad por Discord ID estable.
- Datos de diagnóstico limitados: TTR ID, plan, versión, dispositivos y errores de autenticación permitidos.
- No adjuntar JWT, secretos, cookies TikTok, contraseñas ni tokens.
- Agentes Team solo diagnóstico salvo rol administrativo específico.
- Canal privado de divulgación responsable, reglas de pruebas autorizadas, seguimiento, clasificación por gravedad, corrección prioritaria y reconocimiento opcional. Recompensas económicas quedan para futuro.

## 18. Auditoría, pruebas y release gates

- Pruebas automáticas en cada actualización; auditorías profundas antes de versiones importantes.
- Auditoría externa antes del lanzamiento público y después de incidentes graves.
- Pruebas: APK alterada, FREE→FULL, OAuth/PKCE/state, firma/nonce/replay, device binding, reloj, lease, webhooks falsos/duplicados/fuera de orden, invitaciones, reemplazos, escalada administrativa, rate limits, SQL injection, CSRF/XSS, backups y restore.
- Pruebas de regresión obligatorias: conexión LIVE, cola de comentarios, Piper, regalos/colas, likes, estadísticas, Panel, Historial, automatizaciones y actualizador.
- No publicar con vulnerabilidades críticas/altas sin resolver o sin evaluación formal de riesgo.
- Despliegue backend gradual; detener si hay anomalías. Rollback sin recuperar privilegios revocados.

## 19. Protección de sistemas existentes

La capa de autenticación/membresías no debe:
- detener, reiniciar o modificar el conector TikTok LIVE;
- desconectar LIVE al fallar el backend o revocar sesión TTR;
- introducir llamadas de red por cada evento LIVE;
- bloquear la cola de comentarios, TTS, Piper, regalos, likes o estadísticas locales;
- almacenar contenido LIVE en la base de membresías.

La integración se realiza en los puntos de entrada de funciones protegidas y en la interfaz de usuario. El motor LIVE permanece aislado.

## 20. Plan de implementación por fases

1. **Auditoría del repositorio y contratos:** identificar puntos de integración sin tocar motores LIVE; confirmar package/app links, dominio, Discord guild/role IDs y modelo de despliegue.
2. **Backend base:** Cloudflare Worker, D1, Durable Objects, migraciones, validación, logging sin secretos, rate limits y entornos Staging/Producción separados.
3. **Identidad:** OAuth Discord PKCE, App Links, cuentas TTR, TTR ID, sesiones rotatorias y registro de dispositivos.
4. **Membresías:** MembershipProvider Discord, permisos granulares, lease firmado y modo Free/offline.
5. **Guest:** invitaciones 24h, aceptación, suspensión, reemplazos y límites atómicos.
6. **Android UI:** pantalla de cuenta, estado de plan, perfil, TTR ID, dispositivos, invitaciones y recuperación, manteniendo el motor LIVE aislado.
7. **Seguridad avanzada:** firmas de solicitudes, anti-replay, detección de APK manipulada, rate limiting y Admin Safe Mode.
8. **Admin Panel y soporte:** roles, MFA/FIDO2, auditoría y tickets.
9. **Backups, privacidad y observabilidad:** exportación, eliminación, restauración, alertas y políticas públicas.
10. **Pruebas y auditoría externa:** staging, regresión LIVE, penetración, correcciones y release gates.
11. **Ko-fi futuro:** segundo MembershipProvider y webhooks autenticados, sin migrar identificadores internos.

## 21. Decisiones y datos pendientes antes de producción

No inventar ni guardar valores ficticios como si fueran reales. Deben confirmarse/configurarse en entornos protegidos:

- Discord Application ID, Redirect URI, Guild ID y Role ID(s) de FULL.
- Método definitivo de verificación de rol Discord (OAuth member scope o bot server-side).
- Dominio HTTPS propio para API, OAuth callback, App Links y `assetlinks.json`.
- Cloudflare account, Worker names, D1 database IDs, Durable Object bindings y entornos.
- Política exacta de roles y credenciales del bot Discord.
- Claves de firma/rotación y almacenamiento en Cloudflare Secrets.
- IDs y verificación de cuenta Ko-fi cuando se integre.
- Reglas y canal oficial del servidor Discord para soporte y divulgación responsable.
- Texto legal revisado para los países donde se distribuya la app.
- Decisión de proveedores y costos de auditoría externa.
- Detalles finales de exportación y formato de backups locales.

## 22. Estado de implementación

Este documento registra el diseño y las decisiones aprobadas; **no significa que las funciones estén implementadas**. Cada fase debe añadirse mediante cambios pequeños en `login-acceso`, con pruebas y revisión. No publicar a `main`, no desplegar Producción y no tocar secretos hasta que la configuración real esté validada y las pruebas pasen.
