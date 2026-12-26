# Firma permanente de APK Android

La variante Android de producción se firma con un keystore privado configurado en GitHub Actions. No subas el archivo JKS, su contenido Base64 ni sus contraseñas al repositorio.

## Secretos requeridos en GitHub Actions

En `avambella-dev/Tik-Tok-Reader`, abre **Settings → Secrets and variables → Actions** y configura:

| Secreto | Uso |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Contenido Base64 del keystore privado |
| `ANDROID_KEYSTORE_PASSWORD` | Contraseña del almacén |
| `ANDROID_KEY_ALIAS` | Alias de la clave de firma |
| `ANDROID_KEY_PASSWORD` | Contraseña de la clave |

No publiques estos valores en Issues, Pull Requests, comentarios, logs ni archivos del repositorio. No se debe asumir un alias concreto: el valor válido es el configurado en `ANDROID_KEY_ALIAS`.

## Flujo de compilación y publicación actual

1. Un push a `main` inicia el workflow **Android APK**.
2. El workflow prepara el entorno Android y Piper, ejecuta `testDebugUnitTest` y compila `assembleRelease`.
3. Compara el certificado de la APK con el certificado del keystore configurado. Si no coinciden, el workflow falla.
4. **Publish latest Tik Tok Reader release** espera a que termine correctamente el workflow Android de `main`, descarga el artefacto de esa ejecución y comprueba el SHA-256.
5. La publicación se crea o actualiza con la etiqueta **Official**, el título **Tik Tok Reader — Updates** y los archivos Android en `avambella-dev/TikTokReader-Releases`.
6. El workflow de Windows adjunta posteriormente el instalador Windows y su SHA-256 a esa misma Release cuando su empaquetado posterior a la publicación Android termina correctamente.

El workflow de publicación utiliza el secreto `RELEASES_REPO_TOKEN` para escribir en el repositorio de releases. No confundas la etiqueta oficial `Official` con publicaciones históricas `latest` del repositorio de código.

## Identidad de firma y actualizaciones

Las versiones destinadas a actualizar una instalación existente deben conservar la misma identidad de firma Android: mismo certificado/keystore y mismo `applicationId` (`com.tiktokreader`). No reemplaces ni regeneres el keystore para una actualización ordinaria.

Android solo acepta una APK como actualización si el paquete y la firma son compatibles y el VersionCode permite la actualización. Una APK debug utiliza `com.tiktokreader.debug` y es una instalación separada.

Si se pierde o reemplaza el keystore de producción, las APK nuevas pueden dejar de ser aceptadas como actualización de instalaciones firmadas con el certificado anterior. Conserva una copia segura del keystore y sus credenciales fuera del repositorio.

Android siempre muestra su confirmación de instalación; una aplicación normal no puede instalar actualizaciones silenciosamente.

## Comprobación antes de publicar

- Verifica que los cuatro secretos existen y corresponden al keystore de producción esperado.
- Comprueba que el workflow Android termina correctamente.
- Confirma que la verificación del certificado pasa.
- Comprueba que la Release `Official` contiene la APK y su archivo SHA-256.
- No distribuyas una APK debug como actualización de producción.
- Prueba el proceso de actualización en un dispositivo antes de anunciar una versión.

La configuración real de firma la determinan `Android/app/build.gradle.kts` y `.github/workflows/android-apk.yml` (ejecuta Gradle desde `Android/`). Mantén este documento sincronizado con esos archivos cuando cambie el proceso.
