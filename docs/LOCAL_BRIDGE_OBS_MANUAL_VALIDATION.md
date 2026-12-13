# LocalBridge · Validación manual en OBS/CEF

Estado: pendiente de ejecución en un equipo Windows con OBS instalado. Este documento es un protocolo de prueba; no representa resultados ya obtenidos.

Alcance:
- Rama: `login-acceso`.
- Aplicación: Tik Tok Reader para Windows.
- Página de emparejamiento: `http://127.0.0.1:8766/`.
- WebSocket local: `ws://127.0.0.1:8765/ws`.
- No habilitar acceso LAN, no cambiar el binding loopback y no usar datos reales sensibles durante las pruebas.

## 1. Registrar el entorno

Completar antes de probar:

| Campo | Valor |
|---|---|
| Commit de `login-acceso` probado | |
| Versión de Tik Tok Reader | |
| Versión de Windows | |
| Versión de OBS Studio | |
| Versión de CEF integrada en OBS | |
| Tipo de fuente | Browser Source |
| Perfil/colección de escenas OBS | |

## 2. Preparación

1. Instalar/ejecutar el artefacto de Windows generado por CI para el commit que se vaya a validar.
2. Abrir Tik Tok Reader y confirmar que el estado indica que LocalBridge está disponible.
3. En OBS, crear una fuente **Browser** y establecer como URL `http://127.0.0.1:8766/`.
4. Mantener desactivada cualquier opción de carga desde archivo local; no sustituir la URL por `file://`.
5. Ajustar un tamaño de lienzo apropiado para el overlay y dejar la fuente visible.

## 3. Matriz de pruebas

Marcar cada resultado solo después de observarlo. Registrar el resultado y cualquier evidencia sin incluir códigos de emparejamiento, cookies ni datos privados.

| ID | Prueba | Resultado esperado | Estado |
|---|---|---|---|
| OBS-01 | Abrir la URL en Browser Source sin emparejar | Se muestra el formulario; no aparece estado conectado ni se reciben comentarios | Pendiente |
| OBS-02 | Generar código en Tik Tok Reader e introducirlo en OBS dentro de los 2 minutos | La página acepta el código y abre la sesión | Pendiente |
| OBS-03 | Enviar un comentario de prueba al LIVE | El overlay muestra nombre y texto; el texto se presenta como texto, no como HTML | Pendiente |
| OBS-04 | Actualizar la Browser Source después de emparejar | La cookie se adjunta automáticamente y la fuente recupera la conexión sin pedir otro código | Pendiente |
| OBS-05 | Ocultar y volver a mostrar la fuente | Si CEF conserva la cookie, la conexión se recupera; registrar si requiere reemparejar | Pendiente |
| OBS-06 | Cerrar y volver a abrir OBS sin cerrar Tik Tok Reader | Registrar si CEF conserva la cookie y si la fuente se reconecta | Pendiente |
| OBS-07 | Reiniciar Tik Tok Reader y volver a abrir la fuente | La sesión anterior debe dejar de autenticar; se requiere un código nuevo | Pendiente |
| OBS-08 | Revocar todas las sesiones desde Settings | Los peers activos se desconectan; el código pendiente también queda invalidado | Pendiente |
| OBS-09 | Reutilizar el código ya consumido | El servidor rechaza el segundo uso | Pendiente |
| OBS-10 | Dejar expirar una sesión emparejada (12 horas) | El WebSocket se desconecta al vencer la sesión y requiere emparejamiento nuevo | Pendiente |
| OBS-11 | Abrir la URL desde otro navegador/origen | No debe poder establecer una sesión WebSocket sin cookie válida y Origin exacto | Pendiente |
| OBS-12 | Probar dos Browser Sources emparejadas y después una novena conexión simultánea | Hasta ocho peers autenticados; la conexión adicional no recibe `bridge_ready` | Pendiente |

## 4. Inspección de seguridad y compatibilidad CEF

En OBS/CEF, comprobar mediante herramientas de depuración disponibles para esa versión:

- La respuesta de emparejamiento entrega la cookie `TTR_BRIDGE_SESSION` con `HttpOnly`, `SameSite=Strict`, `Path=/ws` y expiración limitada.
- La cookie no aparece en el HTML, JavaScript, URL, almacenamiento web accesible por JavaScript ni logs de la aplicación.
- El handshake WebSocket hacia `127.0.0.1:8765/ws` envía la cookie y el Origin exacto `http://127.0.0.1:8766`.
- Un origen diferente, una cookie ausente o una cookie revocada no llega a recibir `bridge_ready`.
- La fuente no genera errores CSP/CEF que impidan ejecutar el script o conectar el WebSocket.
- Confirmar comportamiento de cookies al ocultar/mostrar la fuente, refrescarla, cerrar OBS y cambiar de perfil.

**Nota importante:** la cookie no lleva el atributo `Secure` porque el servicio usa HTTP estrictamente en loopback. No cambiar este comportamiento ni declarar compatibilidad hasta verificar el comportamiento de la versión CEF exacta de OBS. Este diseño no protege frente a malware ni frente a otros procesos ejecutados con el mismo usuario de Windows.

## 5. Registro de resultados

Para cada prueba fallida registrar:
- ID de prueba.
- Pasos mínimos para reproducir.
- Resultado esperado y resultado observado.
- Versión de OBS y CEF.
- Mensaje de error sanitizado (sin cookies, códigos, cabeceras de autorización ni contenido privado).
- Si el problema persiste después de reiniciar OBS y Tik Tok Reader.

## 6. Criterio de aceptación

La integración no se declara compatible con OBS hasta que OBS-01 a OBS-09 y OBS-11 se completen satisfactoriamente en la versión CEF registrada, sin bypass de autenticación ni exposición de secretos. OBS-10 puede validarse con una prueba acelerada automatizada; la expiración real debe mantenerse cubierta por CI. OBS-12 debe complementarse con la prueba automatizada del límite de ocho peers.

No desplegar el Worker, no fusionar a `main`, no publicar un release y no modificar el LocalBridge de Android como parte de esta validación.
