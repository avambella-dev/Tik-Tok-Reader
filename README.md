# Tik Tok Reader

Tik Tok Reader es una aplicación para Android y Windows orientada a la lectura y gestión de eventos de transmisiones públicas de TikTok LIVE, con síntesis de voz, herramientas de audio e integraciones locales.

> El conector LIVE utiliza el protocolo Webcast comunitario de TikTok. No es una API oficial y puede verse afectado por cambios, límites o disponibilidad del servicio.

## Plataformas

| Plataforma | Proyecto | Tecnología |
|---|---|---|
| Android | `Android/app/` | Kotlin, Jetpack Compose y Material 3 |
| Windows | `Windows/` | Kotlin/JVM y Compose Desktop |

Las dos aplicaciones tienen proyectos, procesos de compilación y empaquetado independientes. Los cambios documentales o del workflow de Windows no requieren modificar el módulo Android.

## Android

Configuración declarada en `Android/app/build.gradle.kts`:

- Paquete de producción: `com.tiktokreader`.
- Paquete de depuración: `com.tiktokreader.debug`.
- Namespace Kotlin: `com.myclivebot`.
- Versión declarada: `0.13.23` (VersionCode `40`).
- Android mínimo: API 26; Target SDK: 35.
- JDK: 17.

La aplicación incluye conexión LIVE, procesamiento y filtrado de comentarios/eventos, colas de voz, motores Piper y Edge, DJ Music, historial, perfiles, ajustes, diagnóstico y actualización. La disponibilidad de cada función depende de su pantalla, configuración y servicios correspondientes.

## Windows

La aplicación de escritorio se mantiene en `Windows/`. Incluye interfaz Compose Desktop, conexión LIVE, filtros y procesamiento de eventos, motores de voz, historial SQLite, DJ Music, automatizaciones, puente WebSocket local y actualizador propio.

Consulta [Windows/README.md](Windows/README.md) para requisitos, estado de validación y compilación.

## Compilación Android

Requisitos principales: JDK 17, Android SDK Platform 35, Build Tools 35.0.0, NDK 27.0.12077973, CMake 3.22.1 y Gradle 8.11.1.

El proyecto Gradle Android completo está dentro de `Android/` (incluye `app/`, scripts y configuración). Con JDK 17, Android SDK y las dependencias Piper preparadas:

```bash
cd Android
gradle testDebugUnitTest assembleDebug --no-daemon
```

El workflow `.github/workflows/android-apk.yml` trabaja desde `Android/`, prepara dependencias nativas, ejecuta pruebas unitarias y compila. En ejecuciones de publicación de `main`, genera una APK Release y verifica su certificado frente al keystore configurado en GitHub Actions.

## Publicaciones oficiales

1. `Android APK` ejecuta pruebas y compila la APK Release para `main`.
2. `Publish latest Tik Tok Reader release` valida los artefactos y publica/actualiza la etiqueta `Official` en `avambella-dev/TikTokReader-Releases`.
3. `Tik Tok Reader para Windows` ejecuta pruebas y empaqueta MSI/EXE; después de una publicación Android exitosa en `main`, adjunta el instalador y su SHA-256 a la misma Release `Official`.
4. `DiscordAvisosUpdates` envía el aviso cuando finaliza correctamente el empaquetado de Windows.

La Release oficial se titula **Tik Tok Reader — Updates** y utiliza la etiqueta **Official**. No debe confundirse con publicaciones históricas del repositorio de código.

## Workflows

- `.github/workflows/android-apk.yml`: pruebas y compilación Android.
- `.github/workflows/publish-latest-release.yml`: publicación Android en la Release `Official`.
- `.github/workflows/windows-exe.yml`: pruebas y empaquetado Windows.
- `.github/workflows/DiscordAvisosUpdates.yml`: aviso de actualización en Discord.
- `.github/workflows/membership-backend.yml` y `.github/workflows/membership-staging-d1-migrations.yml`: validaciones del backend y migraciones de staging; no implican que el backend esté desplegado en producción.

## Seguridad y validación

- No guardes keystores, contraseñas, tokens, cookies privadas ni secretos en el repositorio.
- El puente local de integración debe permanecer limitado a loopback salvo que exista autenticación y una revisión de seguridad específica.
- Los modelos de voz y dependencias pueden tener licencias distintas; revisa los avisos de terceros antes de redistribuir.
- Las pruebas de GitHub Actions no sustituyen las pruebas manuales en dispositivos Android y equipos Windows reales.
- Antes de publicar, comprueba versiones, VersionCode Android, firma, hashes e instaladores.

## Documentación

- [Android: proyecto y compilación](Android/README.md)
- [Windows: estado, requisitos y compilación](Windows/README.md)
- [Firma permanente de APK Android](docs/ANDROID_RELEASE_SIGNING.md)
