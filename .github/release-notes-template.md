<div align="center">

  <!-- ICONO PRINCIPAL (Puedes reemplazar esta URL por la ruta raw de tu propio SVG en el repo) -->
  <img src="https://raw.githubusercontent.com/avambella-dev/Tik-Tok-Reader/refs/heads/main/icon/1000559989.png" alt="TikTokReader Official Icon" width="200" height="230" />

  <h1>Tik Tok Reader — Mobile &amp; Windows</h1>
  <p><strong>TikTokReader· Centro de Control y Síntesis Neural Local para TikTok LIVE en Android y PC</strong></p>

  <p>
    <img src="https://img.shields.io/badge/Android-0.13.16_(Code_33)-a855f7?style=for-the-badge&logo=android&logoColor=white" alt="Android 0.13.16 VersionCode 33" />
    <img src="https://img.shields.io/badge/Windows-0.13.16_x64-0ea5e9?style=for-the-badge&logo=windows&logoColor=white" alt="Windows 0.13.16" />
    <img src="https://img.shields.io/badge/Kotlin-Jetpack_Compose-7f52ff?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin Jetpack Compose" />
    <img src="https://img.shields.io/badge/TTS-Piper_Local_Offline-10b981?style=for-the-badge" alt="Piper Local TTS" />
    <img src="https://img.shields.io/badge/Canal-Oficial_Stable-1e293b?style=for-the-badge" alt="Canal Oficial" />
  </p>

  <br />

  <!-- CUADRO DE PLATAFORMAS CON ICONOS SVG -->
  <table>
    <tr>
      <td align="center" width="50%">
        <br />
        <img src="https://api.iconify.design/lucide/smartphone.svg?color=%23a855f7&width=52&height=52" alt="Android Mobile" width="52" height="52" />
        <br /><br />
        <strong>Android Mobile</strong>
        <br />
        <code>v{{ANDROID_VERSION}}</code> · <code>VersionCode: {{ANDROID_VERSION_CODE}}</code>
        <br />
        <sub>Servicio en segundo plano, TTS Piper local y puente WebSocket</sub>
        <br /><br />
      </td>
      <td align="center" width="50%">
        <br />
        <img src="https://api.iconify.design/lucide/monitor.svg?color=%230ea5e9&width=52&height=52" alt="Windows Desktop" width="52" height="52" />
        <br /><br />
        <strong>Windows Desktop</strong>
        <br />
        <code>WindowsVersionName: {{WINDOWS_VERSION}}</code>
        <br />
        <sub>Cliente de escritorio con lectura neural offline</sub>
        <br /><br />
      </td>
    </tr>
  </table>

  <!--
  VersionName: {{ANDROID_VERSION}}
  VersionCode: {{ANDROID_VERSION_CODE}}
  WindowsVersionName: {{WINDOWS_VERSION}}
  -->

</div>

---

> [!IMPORTANT]
> **Actualización oficial de TikTokReader (`Android v{{ANDROID_VERSION}}` · `VersionCode: {{ANDROID_VERSION_CODE}}` | `Windows v{{WINDOWS_VERSION}}`).** El conector opera mediante el protocolo Webcast comunitario de TikTok en ambas plataformas sin solicitar contraseña ni cookies de sesión de tu cuenta.

## <img src="https://api.iconify.design/lucide/sparkles.svg?color=%23a855f7&width=22&height=22" alt="" width="22" height="22" /> Capacidades Principales en esta Versión

<table>
  <thead>
    <tr>
      <th align="left">Módulo</th>
      <th align="left">Especificación Técnica (Mobile &amp; Windows)</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><img src="https://api.iconify.design/lucide/radio.svg?color=%23a855f7&width=16&height=16" alt="" width="16" height="16" /> <strong>Conector Webcast &amp; Cookie</strong></td>
      <td>Conexión directa por nombre de usuario con ejecución persistente (Foreground Service en Android y cliente de escritorio en Windows). Captura resiliente de cookie anónima <code>ttwid</code> por HTTP con respaldo mediante <code>WebView</code> invisible <em>single-flight</em> (sondeo hasta 30 s sin abrir navegador).</td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/volume-2.svg?color=%2338bdf8&width=16&height=16" alt="" width="16" height="16" /> <strong>Síntesis Neural Piper</strong></td>
      <td>Procesamiento 100% local sin enviar comentarios a servidores externos. Catálogo descargable (ES-MX, ES-ES, ES-AR), voces comunitarias (Cortana Latino, Jarvis EN-US) y rotación aleatoria bloqueada por idioma.</td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/layers.svg?color=%2310b981&width=16&height=16" alt="" width="16" height="16" /> <strong>Cola Dual de Baja Latencia</strong></td>
      <td>Carril acotado para comentarios (descarta el mensaje pendiente más antiguo si hay saturación sin cortar el audio actual) y carril prioritario independiente para regalos y nuevos seguidores.</td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/terminal.svg?color=%23f59e0b&width=16&height=16" alt="" width="16" height="16" /> <strong>Automatizaciones Locales</strong></td>
      <td>Comandos personalizados (<code>!redes</code>, <code>!discord</code>, <code>!youtube</code>, <code>!horario</code>) con variables <code>{user}</code> y <code>{command}</code>, bienvenida al primer comentario y alertas de regalos por umbral con <code>{user}</code> y <code>{count}</code>.</td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/shield-check.svg?color=%23a855f7&width=16&height=16" alt="" width="16" height="16" /> <strong>Moderación &amp; Filtros en Vivo</strong></td>
      <td>Limpieza Unicode de nombres hablados, filtro exclusivo de seguidores (<code>is_follower</code> / <code>follow_status</code>), lista de palabras/usuarios ignorados y ajustes de voz/velocidad sin reconectar el LIVE.</td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/webhook.svg?color=%2338bdf8&width=16&height=16" alt="" width="16" height="16" /> <strong>Puente WebSocket Local</strong></td>
      <td>Servidor integrado restringido estrictamente a <code>127.0.0.1:8765</code> (loopback) con emisión en tiempo real de eventos <code>live_comment</code> y telemetría <code>live_stats</code> para integración local y overlays en OBS Studio.</td>
    </tr>
  </tbody>
</table>

---

## <img src="https://api.iconify.design/lucide/download.svg?color=%2310b981&width=22&height=22" alt="" width="22" height="22" /> Guía Rápida de Instalación

### <img src="https://api.iconify.design/lucide/smartphone.svg?color=%23a855f7&width=18&height=18" alt="" width="18" height="18" /> Android (`v{{ANDROID_VERSION}}` · `VersionCode: {{ANDROID_VERSION_CODE}}`)

1. Descarga el archivo **`.apk`** adjunto en la sección **Assets** al final de esta publicación.
2. Autoriza la instalación desde orígenes desconocidos si Android lo solicita.
3. Abre **TikLBot**, descarga al menos un modelo de voz **Piper** desde el catálogo interno (requiere conexión inicial).
4. Ingresa el `@usuario` del creador que esté transmitiendo en vivo y pulsa **Iniciar**.

### <img src="https://api.iconify.design/lucide/monitor.svg?color=%230ea5e9&width=18&height=18" alt="" width="18" height="18" /> Windows (`WindowsVersionName: {{WINDOWS_VERSION}}`)

1. Descarga el paquete para Windows (**`.zip`** o **`.exe`**) desde la sección **Assets**.
2. Extrae el contenido en una carpeta local con permisos de escritura para guardar los modelos de voz.
3. Ejecuta **TikLBot**, selecciona y descarga tu voz **Piper** desde el gestor integrado.
4. Escribe el `@usuario` del LIVE activo, pulsa **Iniciar** y conecta tus overlays de OBS a `ws://127.0.0.1:8765` si lo deseas.

> [!NOTE]
> El servidor WebSocket local (`127.0.0.1:8765`) nunca se expone a la red Wi-Fi ni a Internet en ninguna de las dos plataformas. Al finalizar tu transmisión, detén el servicio desde la app o desde la notificación persistente.

---

## <img src="https://api.iconify.design/lucide/user.svg?color=%23a855f7&width=22&height=22" alt="" width="22" height="22" /> About Me

Desarrollado por **A. Vambella Dev**. Proyecto independiente enfocado en herramientas locales de baja latencia, síntesis neuronal offline y utilidades en tiempo real para creadores de contenido.

> [!CAUTION]
> **Aviso Legal:** **Tik Tok Reader no está afiliado a TikTok** ni a ByteDance. Es un cliente independiente que interactúa únicamente con transmisiones públicas mediante protocolos comunitarios.

<table>
  <thead>
    <tr>
      <th align="left">Categoría</th>
      <th align="left">Enlaces Oficiales</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td><img src="https://api.iconify.design/lucide/share-2.svg?color=%2338bdf8&width=16&height=16" alt="" width="16" height="16" /> <strong>Redes Sociales</strong></td>
      <td>
        <a href="https://github.com/TU_USUARIO"><img src="https://cdn.simpleicons.org/github/e2e8f0" alt="" width="15" height="15" /> GitHub</a> &nbsp;·&nbsp;
        <a href="https://www.tiktok.com/@TU_USUARIO"><img src="https://cdn.simpleicons.org/tiktok/e2e8f0" alt="" width="15" height="15" /> TikTok</a> &nbsp;·&nbsp;
        <a href="https://youtube.com/@TU_CANAL"><img src="https://cdn.simpleicons.org/youtube/ef4444" alt="" width="15" height="15" /> YouTube</a> &nbsp;·&nbsp;
        <a href="https://x.com/TU_USUARIO"><img src="https://cdn.simpleicons.org/x/e2e8f0" alt="" width="15" height="15" /> X (Twitter)</a>
      </td>
    </tr>
    <tr>
      <td><img src="https://cdn.simpleicons.org/discord/5865F2" alt="" width="16" height="16" /> <strong>Comunidad Discord</strong></td>
      <td>
        <a href="https://discord.gg/TU_INVITACION">Unirse al servidor oficial de Discord (Soporte, actualizaciones y reportes)</a>
      </td>
    </tr>
    <tr>
      <td><img src="https://api.iconify.design/lucide/heart.svg?color=%23ec4899&width=16&height=16" alt="" width="16" height="16" /> <strong>Donaciones &amp; Apoyo</strong></td>
      <td>
        <a href="https://ko-fi.com/TU_USUARIO"><img src="https://cdn.simpleicons.org/kofi/38bdf8" alt="" width="15" height="15" /> Ko-fi</a> &nbsp;·&nbsp;
        <a href="https://paypal.me/TU_USUARIO"><img src="https://cdn.simpleicons.org/paypal/0ea5e9" alt="" width="15" height="15" /> PayPal</a>
      </td>
    </tr>
  </tbody>
</table>
