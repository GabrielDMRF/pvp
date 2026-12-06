# Panel PracticeTournament en Vercel

El panel es una aplicación estática más funciones Node.js. Vercel aloja la interfaz, el inicio de sesión, el proxy administrativo y el endpoint WebSocket. El plugin Paper conserva el acceso a SQLite y al estado vivo del servidor mediante una API REST autenticada.

## Despliegue

1. Crea un proyecto Vercel desde este repositorio y configura `dashboard` como **Root Directory**.
2. Usa el preset **Other**, Node.js 20 o posterior y el directorio de salida `public`. Habilita Fluid Compute para el endpoint WebSocket.
3. Configura estas variables en Vercel (Production y Preview solo si también se usarán):
   - `PANEL_ORIGIN`: origen exacto del panel, por ejemplo `https://pvp.example.com`.
   - `PANEL_PASSWORD`: contraseña administrativa única de al menos 16 caracteres.
   - `PANEL_SESSION_SECRET`: secreto aleatorio de al menos 32 caracteres.
   - `PAPER_API_URL`: URL HTTPS del túnel o proxy que llega a la API del plugin.
   - `PAPER_API_TOKEN`: el mismo token aleatorio configurado en Paper.
4. Genera secretos distintos desde PowerShell con Node.js; ejecuta el comando dos veces y conserva las salidas fuera del repositorio:

   ```powershell
   node -e "console.log(require('node:crypto').randomBytes(32).toString('base64url'))"
   ```

5. En `plugins/PracticeTournament/config.yml`, habilita la API y conserva el bind local:

   ```yaml
   api:
     enabled: true
     bind-address: "127.0.0.1"
     port: 8765
     token: "EL_MISMO_TOKEN_ALEATORIO_DE_PAPER_API_TOKEN"
     max-request-bytes: 16384
   ```

6. Configura un túnel HTTPS saliente desde la máquina de Paper hacia `http://127.0.0.1:8765` y usa su hostname como `PAPER_API_URL`. No abras directamente el puerto 8765 a Internet. Mantén el token fuera de los archivos del panel y del navegador.
7. Configura reglas de rate limiting para `/api/login` en Vercel. El limitador de inicio de sesión de la función es una defensa adicional por instancia, no un contador global.
8. Reinicia Paper y despliega Vercel. La API no habilita CORS; el navegador solo accede a las rutas protegidas del mismo origen de Vercel.

`dashboard/.env.example` enumera las variables para desarrollo; no contiene credenciales reales. Las cookies de sesión son `HttpOnly`, `SameSite=Strict`, firmadas por HMAC y caducan a las ocho horas. Los cambios administrativos requieren sesión y comprobación del origen; el token Paper solo se utiliza en funciones del servidor.

Ejecuta `npm test` dentro de `dashboard` para verificar el firmado de sesión y el rechazo de cookies modificadas.

## Alcance del panel

- Resumen en vivo de jugadores, servidor, arenas, torneos y kits; actualizaciones WebSocket con reconexión y refresco periódico de respaldo.
- Creación, inicio, reanudación y cancelación de torneos.
- Habilitar/deshabilitar, restaurar y cambiar compatibilidad de arenas existentes. Las ubicaciones y límites se configuran dentro del juego.
- Consultar clasificaciones y actualizar los tres ajustes numéricos permitidos. Estos últimos se guardan en `config.yml` y requieren reinicio para surtir efecto.
- No se ofrece consola remota, ejecución arbitraria de comandos ni edición libre de YAML.

El plugin expone `/api/v1/snapshot`, `/api/v1/leaderboard`, acciones de `/api/v1/tournaments`, acciones acotadas de `/api/v1/arenas` y `/api/v1/configuration`. Todas requieren `Authorization: Bearer <token>`. Los endpoints de administración son accesibles desde Vercel, no directamente desde el navegador.

Vercel documenta soporte WebSocket de Functions como beta pública y cierra conexiones al alcanzar la duración máxima configurada (300 segundos aquí); el panel reconecta y vuelve a solicitar el estado. Consulta [la guía oficial de WebSocket de Vercel](https://vercel.com/kb/guide/do-vercel-serverless-functions-support-websocket-connections) y confirma que la beta esté habilitada en el proyecto.
