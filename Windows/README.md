# Tik Tok Reader para Windows

Aplicación de escritorio independiente basada en Kotlin/JVM y Compose Desktop. Todo el código de esta adaptación vive dentro de `Windows/`; no sustituye ni modifica el módulo Android `app/`.

## Estado de la adaptación

El proyecto Windows incluye:

- Interfaz Compose Desktop con navegación para Home, Chat en vivo, Historial, DJ Music, Voces, Automatizaciones y Settings.
- Transporte TikTok LIVE JVM con parser protobuf, heartbeat, ACK, reconexión y procesamiento serial de eventos.
- Chat, filtros, pipeline de lectura y colas de voz.
- Motores Edge TTS, TikTok TTS, TikFinity y Piper local.
- Preferencias persistentes, filtros, alertas, plantillas y comandos personalizados.
- Historial local SQLite.
- Consulta del perfil público de TikTok, avatar y estado LIVE.
- Puente WebSocket local limitado a `127.0.0.1:8765`.
- Automatizaciones para eventos LIVE y comandos locales.
- DJ Music integrado con búsqueda y reproducción de YouTube, cola y solicitudes `!play`.
- Actualizador de PC que valida el instalador descargado mediante SHA-256.

La presencia de una pantalla o control no garantiza que una función esté habilitada para todos los usuarios o escenarios.

## Validación pendiente en equipos Windows

Antes de declarar completa la conversión, se deben realizar pruebas en un equipo Windows real:

- Recuperación de `ttwid` mediante WebView y conexión real a TikTok LIVE.
- Motores de voz, latencia, cancelación y salida de audio.
- DJ Music y controles de reproducción.
- Historial y automatizaciones durante una transmisión real.
- Instalación limpia y actualización desde una versión anterior.
- Icono nativo, instalador y comportamiento de UAC.

Las pruebas de GitHub Actions y las pruebas unitarias no sustituyen estas comprobaciones manuales.

## Requisitos de compilación

- Windows.
- JDK 17.
- Gradle 8.11.1.
- WiX Toolset 3.
- Inno Setup 6.

Desde PowerShell, en la raíz del repositorio:

```powershell
gradle -p Windows test packageMsi --no-daemon
& "C:\Program Files (x86)\Inno Setup 6\ISCC.exe" "Windows/installer/TikTokReader.iss"
```

El instalador EXE se genera en:

```text
Windows/build/installer/TikTokReader-Windows-Setup.exe
```

El workflow genera el icono ICO desde el SVG antes de empaquetar, calcula SHA-256 y carga los instaladores como artefactos.

## Versionado

La versión Windows se declara independientemente en `Windows/build.gradle.kts`. No debe inferirse que coincide con la versión Android. Actualiza la versión Windows solo cuando exista una publicación Windows correspondiente y se haya comprobado el flujo de actualización.

## Publicación y actualizaciones

El workflow `.github/workflows/windows-exe.yml`:

1. Ejecuta pruebas y empaqueta MSI/EXE.
2. Valida que el instalador EXE exista y tenga un tamaño razonable.
3. Genera un archivo SHA-256 y carga ambos archivos como artefactos.
4. Después de una publicación Android exitosa desde `main`, adjunta el instalador y su hash a la Release **Official** de `avambella-dev/TikTokReader-Releases`.

El actualizador de Windows debe consultar la misma publicación oficial y validar metadatos y SHA-256 antes de ejecutar el instalador. La etiqueta oficial es `Official`; no debe documentarse como `latest` salvo que el código del actualizador y el workflow se cambien expresamente para usar esa etiqueta.

## Licencias de terceros

El runtime Piper JNI incluye componentes nativos con licencias propias. Consulta `THIRD_PARTY_NOTICES.md` y los avisos incluidos en los recursos. Los modelos de voz se descargan por separado y conservan sus propias condiciones de uso.
