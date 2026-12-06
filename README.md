# PracticeTournament

Plugin Maven para Paper 1.21.11 y Java 21.

## Módulos implementados hasta ahora

- Spawn persistente mediante `/setspawn`; `/spawn` vuelve allí y los jugadores aparecen en ese punto al entrar o reaparecer fuera de una sesión.
- Barra rápida configurable en `plugins/PracticeTournament/hotbar.yml`, con accesos directos a modos, grupos, amistades, perfil, torneos, ajustes, clasificación, salida de actividad y spawn. Sus objetos se protegen frente a pérdida y movimiento. El menú central organiza cola 1v1, FFA individual y por equipos, retos 2v2/3v3, gestión de grupos, solicitudes de amistad, retos pendientes y torneos; las listas largas se dividen en páginas.
- SQLite inicializado en un hilo de trabajo dedicado, con migraciones versionadas, WAL, claves foráneas y tablas base para jugadores, estadísticas, amistades, arenas, partidas y torneos.
- Servicio de captura y restauración persistente del estado del jugador (inventario, armadura, mano secundaria, experiencia, vida, hambre, efectos, modo de juego, vuelo y ubicación), integrado en los duelos 1v1 iniciales.
- Gestión de grupos: creación, invitaciones con caducidad, aceptar/rechazar, expulsar, salir, transferir liderazgo, disolver, privacidad pública/privada y bloqueo de invitaciones.
- Carga y validación de kits desde YAML; incluye Sword, Axe, UHC, NoDebuff, Pot, SMP, Custom y Crystal, con compatibilidad por modalidad, objetos, armadura, encantamientos, pociones, efectos, vida y hambre. La API `enterSession` guarda primero el estado del jugador y aplica el kit en el hilo del servidor.
- Gestión administrativa de arenas: selección de límites, puntos de aparición por equipo, captura y restauración de instantáneas comprimidas por lotes, reserva exclusiva y recuperación al reiniciar. Los cambios de bloques se protegen mientras la arena no está en uso; la arena queda deshabilitada si la captura, persistencia, restauración o verificación falla.
- Retos 1v1 por kit con aceptación, rechazo y caducidad. Antes de aplicar un kit se persiste el estado de cada participante; al terminar se restauran los estados y la instantánea de la arena. Las victorias, derrotas, bajas y muertes se guardan en SQLite y se consultan con `/stats`.
- Retos de grupo 2v2 y 3v3 entre líderes, con validación de integrantes conectados, aceptación/rechazo, kits compatibles, combate entre equipos, espectadores al ser eliminado, restauración de estados y estadísticas por jugador.
- Amistades persistentes en SQLite, con solicitudes temporales entre jugadores conectados, aceptar/rechazar, lista ordenada por conexión y eliminación bidireccional.
- FFA individual por kit, con sesiones que reservan arena, guardan/restauran el estado del jugador, limitan los combates a participantes de la misma sesión, reaparecen con el kit y registran bajas/muertes.
- FFA por equipos: el líder registra un grupo de al menos dos miembros en una sesión compartida; se bloquea el daño entre compañeros, cada jugador reaparece con su kit y las bajas/muertes quedan separadas de las estadísticas FFA individuales.
- Torneos individuales de eliminación directa 1v1 para hasta 32 participantes, con cuadro persistente, pases por bye, reanudación tras reinicios y pausa segura ante fallos.
- Panel web administrativo para Vercel, API REST del plugin protegida con token y actualizaciones WebSocket con reconexión. Permite consultar el estado, jugadores, arenas, torneos y clasificaciones; gestionar torneos, disponibilidad/compatibilidad/restauración de arenas y un conjunto limitado de ajustes.

## Configuración y comandos

`database.yml`, `parties.yml`, `kits.yml` y `arenas.yml` se copian al directorio del plugin al iniciar y no se sobrescriben en actualizaciones. El archivo SQLite se mantiene dentro del directorio del plugin. `parties.yml` define tamaño máximo, caducidad de invitaciones y política cuando el líder se desconecta. En `kits.yml`, las ranuras del inventario van del 0 al 35 y los identificadores de modalidad son los que usará Practice. `arenas.yml` limita el tamaño de las regiones y el trabajo de captura/restauración por tick. La API administrativa está desactivada por defecto y escucha en `127.0.0.1`; sigue [la guía de despliegue del panel](./dashboard/README.md) antes de habilitarla.

Comandos disponibles: `/setspawn`, `/spawn`, `/grupo` (alias `/party`), `/arena`, `/duelo` (alias `/duel`), `/cola` (alias `/queue`), `/ffa`, `/torneo` (alias `/tournament`), `/estadisticas` (alias `/stats`), `/clasificacion` (alias `/top`) y `/amigos` (alias `/friends`).

Flujo para preparar una arena: `/arena crear <id>`, marcar los límites con `/arena esquina1 <id>` y `/arena esquina2 <id>`, añadir puntos de aparición con `/arena aparicion <id> <equipo>` y crear la copia inicial con `/arena instantanea <id>`. Configura modalidades y kits con `/arena configurar <id> <modalidades|todos> <kits|todos>`; usa listas separadas por comas o `*` para permitir todos. Después de revisar el área, `/arena habilitar <id>` la habilita. Se necesitan puntos seguros para los equipos usados por la modalidad; añade uno por jugador y equipo. `/arena restaurar <id>`, `/arena deshabilitar <id>`, `/arena estado <id>` y `/arena listar` administran o consultan la arena. Todas las posiciones deben estar en el mismo mundo donde se creó.

Un jugador puede iniciar un reto con `/duelo <jugador> <kit>`; el objetivo responde `/duelo aceptar` o `/duelo rechazar`. También puede buscar un rival con `/cola entrar <kit>` y salir con `/cola salir`. La barra rápida abre un selector de kit para la cola 1v1, muestra `/estadisticas` y la `/clasificacion`. Los duelos y las colas requieren kits compatibles con `1v1` y arenas habilitadas con un punto de aparición seguro para cada equipo.

Gestiona duelos entre grupos con `/duelo grupo <líder> <kit>`; el otro líder responde `/duelo grupo aceptar` o `/duelo grupo rechazar`. Los dos grupos deben tener 2 o 3 integrantes y una arena compatible con modalidad `2v2` o `3v3`, con un punto de aparición por jugador en cada equipo. Consulta las clasificaciones con `/clasificacion 2v2 [kit]` y `/clasificacion 3v3 [kit]`. Gestiona amistades con `/amigos invitar <jugador>`, `/amigos aceptar <jugador>`, `/amigos rechazar <jugador>`, `/amigos eliminar <jugador>` y `/amigos lista`. Las solicitudes se cancelan al desconectarse el jugador invitado y caducan según `friends.invitation-expiry-seconds` en `config.yml`.

Entra a FFA individual con `/ffa entrar <kit>` o a FFA por equipos con `/ffa equipo entrar <kit>` (solo líder, grupo de al menos dos jugadores); sal con `/ffa salir`. Consulta las clasificaciones con `/clasificacion ffa [kit]` y `/clasificacion team_ffa [kit]`. Configura arenas con modalidad `ffa` o `team_ffa`, kits compatibles y un punto seguro del equipo 1 por cada espacio simultáneo que quieras ofrecer; `ffa.maximum-players` limita el cupo. Las arenas se restauran al quedar vacía la sesión.

Un administrador crea un torneo con `/torneo crear <nombre> <kit>`; los jugadores se inscriben o retiran con `/torneo entrar <nombre>` y `/torneo salir <nombre>`. Consulta el estado y el cuadro con `/torneo estado <nombre>` y `/torneo cuadro <nombre>`. `/torneo iniciar <nombre>` genera el cuadro; si un combate o la persistencia falla, se pausa y puede reanudarse con `/torneo reanudar <nombre>`. Crear, iniciar, reanudar y cancelar requieren `practice.admin.tournament`.

El panel no ejecuta comandos arbitrarios. Las arenas se crean y se definen en el juego porque requieren ubicaciones físicas; el panel puede habilitar/deshabilitar, restaurar y cambiar compatibilidad de arenas ya creadas. Los ajustes web se limitan a valores numéricos permitidos y requieren reiniciar para aplicarse a las sesiones nuevas. OBS queda fuera del alcance.

## Instalación

Abre el proyecto Maven en IntelliJ IDEA y selecciona Java 21. Compila y empaqueta desde IntelliJ; no se ejecutó ninguna compilación como se solicitó. Copia el JAR resultante a `plugins` del servidor Paper.

Concede `practice.admin.setspawn` a los administradores (OP por defecto), colócate en el punto deseado y ejecuta `/setspawn`.
