# Preparación segura de Cloudflare y Discord

Este documento prepara el alta de infraestructura. **No significa que Cloudflare o Discord ya estén conectados.** No hay IDs, dominios ni credenciales reales incorporados en el repositorio.

## Estado actual

- Worker: código base aislado y ruta de salud; sin despliegue confirmado.
- D1: migración inicial lista; base de datos remota aún no identificada ni creada.
- Durable Objects: arquitectura prevista; clases y bindings de producción aún no implementados.
- Discord OAuth: pendiente de crear/verificar la aplicación, el dominio y la URI de retorno.
- Secretos: ninguno debe añadirse al repositorio, APK o historial de Git.

## Orden de preparación

### 1. Identificar Cloudflare sin compartir credenciales

1. Entrar directamente en el panel oficial de Cloudflare: https://dash.cloudflare.com/
2. Si ya existe una cuenta, revisar si tiene acceso a **Workers & Pages** y **D1 SQL Database**.
3. Si no existe, crearla desde el sitio oficial.
4. Instalar Node.js LTS en el equipo de desarrollo y, desde `backend/`, ejecutar:
   ```sh
   npx wrangler login
   npx wrangler whoami
   ```
5. No copiar aquí tokens de API ni códigos de inicio de sesión. El inicio OAuth de Wrangler debe hacerse directamente en el navegador oficial.

### 2. Crear primero un entorno Staging

- Usar un Worker separado de producción, por ejemplo `tik-tok-reader-membership-staging`.
- Crear una base D1 separada para Staging; nunca probar migraciones sobre una base de producción.
- Aplicar `migrations/0001_initial.sql` únicamente después de revisar el identificador y destino de la base.
- Agregar Durable Objects cuando sus clases, migraciones de namespace y pruebas estén listas.
- Mantener la API de negocio cerrada hasta que OAuth, autorización, firma, límites y auditoría se implementen juntos.

La plantilla `wrangler.example.jsonc` es orientativa. No contiene IDs reales y no debe desplegarse tal cual. Cuando se conozcan el nombre del Worker y el ID de D1, se copiará a `wrangler.jsonc` y se completarán los bindings verificados.

### 3. Preparar Discord Developer Portal

1. Entrar directamente en https://discord.com/developers/applications
2. Comprobar si ya existe una aplicación para Tik Tok Reader; si no, crearla.
3. Guardar el Application ID/Client ID en el registro de configuración no secreta del entorno.
4. No configurar aún una Redirect URI inventada: primero se debe decidir y verificar el dominio HTTPS y el endpoint OAuth del Worker.
5. Mantener Authorization Code + PKCE para el flujo Android. El Client Secret nunca se incluye en Android.
6. Antes de habilitar el login, decidir y probar cómo se verificará el rol del usuario: lectura autorizada de membresía mediante OAuth o consulta desde el backend con un bot instalado en el servidor. No crear un bot ni solicitar permisos de servidor hasta tomar esa decisión.

### 4. Inventario de configuración

**Valores de configuración (no son contraseñas):**
- `APP_ENV`: `staging` o `production`.
- `DISCORD_CLIENT_ID`: Client ID de la aplicación.
- `DISCORD_GUILD_ID`: ID del servidor Discord autorizado.
- `DISCORD_FULL_ROLE_ID`: ID del rol que acredita Full.
- `API_PUBLIC_ORIGIN`: origen HTTPS real del Worker.
- `ANDROID_APP_LINK_HOST`: host HTTPS verificado para App Links.

**Secretos que solo existirán en Cloudflare Worker Secrets:**
- `DISCORD_CLIENT_SECRET`: secreto OAuth de la aplicación.
- `LEASE_SIGNING_PRIVATE_KEY_PEM`: clave privada del backend para firmar leases.
- `DISCORD_BOT_TOKEN`: solo si finalmente se elige verificación de roles mediante bot. Si no se usa ese método, no se crea.

Los nombres son un inventario previsto, no una orden para cargar secretos ahora. No declarar secretos como requeridos hasta que el código que los consume esté implementado y probado.

### 5. Cargar secretos cuando el Worker y el código estén listos

Desde `backend/`, Wrangler permite cargar un secreto con:

```sh
npx wrangler secret put DISCORD_CLIENT_SECRET
npx wrangler secret put LEASE_SIGNING_PRIVATE_KEY_PEM
```

Solo ejecutar el comando del bot si se eligió y configuró la estrategia basada en bot:

```sh
npx wrangler secret put DISCORD_BOT_TOKEN
```

**Advertencia:** `wrangler secret put` crea una nueva versión del Worker y puede desplegarla inmediatamente. Por eso no se ejecuta durante esta fase de preparación. Para desarrollo local, copiar el ejemplo a `.dev.vars`, reemplazar los valores en el equipo local y nunca compartir ni confirmar ese archivo.

### 6. Controles antes de cualquier despliegue

- Verificar que el entorno seleccionado sea Staging.
- Revisar los IDs de cuenta, Worker, D1, Durable Objects, Guild y roles.
- Confirmar el dominio HTTPS, Redirect URI y App Links.
- Confirmar que todos los secretos requeridos existen sin imprimir sus valores.
- Ejecutar typecheck, pruebas de política, pruebas de rutas y validación de migraciones.
- Comprobar que `/health` no exponga datos internos y que las rutas protegidas sigan cerradas hasta completar sus controles.
- No tocar el pipeline LIVE ni introducir cookies/eventos TikTok en este backend.

## Lo que nunca debes enviar por chat o guardar en Git

Client Secret, Bot Token, Cloudflare API Token, claves privadas, recovery codes, refresh tokens o archivos reales `.dev.vars`/`.env`. Si alguno se expone accidentalmente, revocarlo/rotarlo desde el proveedor.
