# mediatel para Linux (AppImage)

Aplicación de escritorio de mediatel empaquetada como AppImage: la
misma experiencia que en Android TV, con los canales de Telegram
como carteles y la galería de cada canal desde su `wdcat.bin`.

Autor: Ángel

## Versión 1.0.20

- **Multimedia de verdad: solo portadas en la galería**. En
  «todos» se ve imagen, vídeo, imagen, vídeo; en Multimedia solo
  las dos imágenes-portada, cada una con su vídeo dentro, y una
  imagen con cinco vídeos es una portada con los cinco. Causa
  raíz de que siguiera sin verse así: una imagen cifrada o
  heredada puede venir como «other», sin MIME y con el trozo
  opaco «….bin» como nombre remoto, y se miraba solo ese nombre
  y nunca el título («portada.jpg»), así que no abría grupo.
  Ahora se miran tipo, MIME y todos los nombres, una portada
  heredada sin señal se reconoce por su `groupTitle`, el orden
  es siempre el del canal/message_id (el número inicial ya no
  entrelaza series que reinician la numeración), las fichas
  duplicadas del mismo mensaje de la caché local se deduplican
  al leer sin resincronizar, el tipo de canal se normaliza entre
  Android («todos») y Linux («all») y la elección de tipo en ⋮
  queda guardada en el canal. Igual cifrado y sin cifrar, foto
  de Telegram sin extensión incluida; un archivo dentro se
  reproduce directo y varios abren el detalle. Android
  equivalente: 1.0.21.

## Versión 1.0.19

- **Multimedia, orden del canal de verdad**: la primera imagen
  por orden de canal/message_id es la portada y todos los
  archivos no-imagen siguientes quedan dentro hasta la próxima
  imagen, cifrado y sin cifrar. En fichas cifradas de wdcat sin
  `originalMessageId` manda el primer trozo (antes se agrupaba
  por el orden del catálogo, que puede venir de nuevo a viejo);
  una imagen guardada como «other» con título sin extensión se
  reconoce por el nombre real del trozo. Galería de portadas en
  orden descendente en «recientes» y ascendente en «antiguos»
  por orden del canal, interior ascendente; el número inicial
  «NNN_» solo ordena si todos los archivos lo llevan. Un solo
  archivo dentro se reproduce directo y varios abren el detalle.
  Android equivalente: 1.0.20 (allí además se corrige el cierre
  al reproducir de la 1.0.19: faltaba el permiso `WAKE_LOCK`
  para `WAKE_MODE_NETWORK` y se retira la extensión FFmpeg).

## Versión 1.0.18

- **Audio y pistas**: botones «🎧 Audio» y «💬 Subtítulos» en el
  reproductor interno; si Chromium expone las pistas del archivo
  se eligen ahí (subtítulos también desactivados) y se recuerda
  la elección por archivo e idioma. Si Chromium no expone las
  pistas de ese MKV/MP4, el aviso lo dice claro y el reproductor
  externo (mpv/VLC) sí las elige. Detección de códec mejorada:
  un MP4 H.264 con AC-3/E-AC-3/DTS/TrueHD ya no se reproduce
  mudo en el interno, se avisa y se ofrece el externo.
- **Apertura y canales grandes**: al abrir se pinta el catálogo
  local y enseguida se lee el wdcat de cada canal para traer
  archivos nuevos y completar portadas en segundo plano, sin
  bloquear. Galería paginada de 120 en 120 con carga al
  desplazar, portadas con carga diferida y búsqueda con pausa.
- **Sincronización por tandas restaurada**: novedades primero y
  después tandas del límite del canal (defecto 1000 mensajes)
  con cursor guardado en wdcat, sin duplicar ni saltar, cifrado
  y sin cifrar. Multimedia sin cifrar igual que cifrado: cada
  imagen abre su grupo y los vídeos siguientes van dentro hasta
  la próxima imagen, sin colapsar todo en la primera portada.
- **Reproducción fluida**: caché LRU de bloques también en claro,
  precarga del siguiente bloque, respuestas de rango de 8 MiB y
  lecturas de catálogo con parada temprana. Sin cambios en el
  formato wdcat. Android equivalente: 1.0.19.

## Versión 1.0.17

- **Multimedia tipo Series/Películas** (como wdMedia): la galería
  muestra solo las portadas; cada imagen (jpg/png/etc.) abre grupo
  y los archivos siguientes son su contenido hasta la próxima
  imagen, también cifrados en wdcat y al sincronizar en abierto, y
  también en catálogos antiguos sin grupo guardado, agrupando por
  la secuencia. Con varios archivos, tocar la portada abre el
  detalle con portada de fondo y póster, contador
  «Total | Vistos | Pendientes» y secciones «Continuar viendo»,
  «Pendientes» y «Vistos» según el último reproducido (los
  anteriores cuentan como vistos); episodios ordenados por número
  inicial «NNN_», miniatura = portada, título sin prefijo ni
  extensión y tamaño, con foco en «Continuar viendo» o en el
  primero. Con un solo archivo se reproduce directamente. El
  último reproducido se guarda en la ficha wdcat
  (`lastPlayedAt`, compatible con catálogos anteriores, donde
  manda la posición guardada) y al terminar un episodio del grupo
  sigue el siguiente. Android equivalente: 1.0.18.

## Versión 1.0.16

- **Exportar `.mediatel` de verdad y con selector de canales**:
  al exportar aparecen los canales actuales marcados con check;
  se desmarcan los que no se quieran y la copia incluye solo los
  marcados, con sus contraseñas y ajustes por canal y su
  histórico, además de la configuración general. Antes de
  exportar se guardan los ajustes editados en pantalla, la
  contraseña vacía usa la general de cifrado (antes no hacía
  nada en silencio) y la copia se verifica descifrándola y
  comprobando el archivo escrito antes de darla por exportada,
  con ruta, canales y tamaño en el aviso. Android equivalente:
  1.0.17, con el mismo selector al exportar.

## Versión 1.0.15

- **Multimedia, un solo archivo dentro**: en la galería se ven
  solo las portadas; cada imagen abre grupo y los archivos
  siguientes pertenecen a esa portada hasta la próxima imagen.
  Con varios archivos dentro (una serie, un disco con sus
  canciones) tocar la portada abre la pantalla del grupo; con
  un solo archivo se reproduce directamente, sin pantalla
  intermedia. Android equivalente: 1.0.16.

## Versión 1.0.14

- **Backup en claro (Markdown)**: en Ajustes, «Descargar backup
  Markdown en claro» genera `mediatel-backup-AAAAMMDD-HHMM.md`
  en texto plano con canales, credenciales de Telegram
  (api_id, api_hash, teléfono, token), sesión y contraseñas
  guardadas (general, por canal y WebDAV; de la de acceso a
  canal protegido solo existe su verificador PBKDF2 y eso se
  anota). Avisa y pide confirmación antes de generarlo, se
  guarda donde elijas con permisos 600 y nunca se sube a
  Telegram ni a ningún servidor. En terminal:
  `exportar-backup [ruta.md]` (pide escribir SI;
  `--confirmo-en-claro` para scripts).
- **Cambiar portada**: en el menú de la ficha (clic derecho),
  «Cambiar portada» abre una ventana para pegar una imagen
  (Ctrl+V o botón), arrastrarla o elegir un archivo; se guarda
  embebida en wdcat (320 y 720 px, WebP) y se republica, así
  que se ve en el otro dispositivo tras Actualizar.
  Android equivalente: 1.0.15.
- **Número máximo de sincronizados** por canal en Ajustes
  (defecto 1000): cada sincronización procesa como máximo esa
  tanda de mensajes, guarda el avance (cursor) en el wdcat y la
  siguiente continúa desde ahí, con aviso de si quedan mensajes
  más antiguos. Buscar/abrir lo ya sincronizado va directo a su
  mensaje desde la ficha, sin resincronizar.
- **Buscar archivos muertos** en el ⋮ del canal: lista trozos
  cifrados huérfanos y previews sueltas que no están en el
  wdcat ni se pueden indexar, con tamaño y fecha, y tras
  confirmación expresa los elimina del canal. Nunca borra nada
  referenciado por el wdcat ni el propio wdcat, y respeta el
  límite de sincronizados al escanear.
- **Canal Multimedia**: nuevo tipo de canal en Ajustes. La
  primera imagen es la portada y los archivos que le siguen
  (vídeo, audio, ebooks o cualquiera) quedan dentro de esa
  portada como grupo wdcat, también subidos cifrados desde la
  app; al tocar la portada se abre la pantalla con todos sus
  archivos y al tocar uno se reproduce/abre. Reutiliza el
  agrupado de «Sincronizar en abierto» sin romper los demás
  canales.
- **Tipo de dispositivo en Ajustes → Telegram**: selector
  Móvil / Android TV / Fire TV visible en la zona de Telegram,
  guardado y aplicado al momento (en Linux, carteles y texto
  más grandes en TV/Fire TV).

## Versión 1.0.9

- **Archivos superiores a 2 GiB**: la subida ya no lee el archivo
  entero en memoria (Node lo rechazaba con «File size … is greater
  than 2 GiB»). Se lee cada trozo por su posición y se sube como
  mensaje independiente: el límite de Telegram es por trozo, no
  del original. Barra de progreso y ficha `wdcat` con el tamaño
  total correctos. Android equivalente: 1.0.10.

## Versión 1.0.8

- **«Actualizar» en el ⋮ del canal** (y comando `actualizar`
  en terminal): relee `wdcat.bin` remoto ignorando la caché
  local (p. ej. tras subir desde otro dispositivo), fusiona
  sin perder favoritos ni posición, repinta la galería y dice
  cuántas fichas hay y cuántas son nuevas. Si no hay wdcat o
  no descifra, avisa y la galería local queda intacta.
  Android equivalente: 1.0.9.

## Versión 1.0.7

- **Terminal por SSH sin pantalla**: los comandos (`estado`,
  `canales`, `iniciar-sesion`, `crear-wdcat`, `subir`,
  `sincronizar`, `ayuda`) ya no inicializan Electron/X11: el
  lanzador de la AppImage los ejecuta como Node puro
  (`ELECTRON_RUN_AS_NODE`), así que funcionan con `DISPLAY`
  vacío. Abrir la gráfica sin pantalla avisa en español en vez
  del error `Missing X server or $DISPLAY` de Chromium. Ya no
  hace falta `xvfb-run`.
- **Bucle de sesión en canal nuevo corregido**: la sesión
  guardada con el llavero del sistema (`enc:`) no se podía leer
  desde la terminal/SSH y pedía iniciar sesión en bucle con la
  sesión ya iniciada, y guardar ajustes podía pisarla. Ahora
  gráfica y terminal comparten el mismo formato de secretos
  (archivo `settings.json` con permisos 0600), la gráfica 1.0.7
  migra la sesión anterior al abrirse una vez, un secreto
  ilegible nunca se pisa al guardar, y el cliente de Telegram
  se recrea si la sesión cambió (importar copia, login en
  terminal). Con sesión iniciada, subir a un canal nuevo crea
  su `wdcat.bin` y sube; el mensaje de sesión solo sale si de
  verdad falta.
- **Barra de progreso en terminal/SSH**: archivo, trozos,
  porcentaje, velocidad y tiempo estimado, con avance dentro
  de cada trozo. En salida no interactiva (log, cron) imprime
  líneas periódicas cada 5 % sin ensuciar.

```sh
ssh tu-servidor
./mediatel-linux-1.0.9.AppImage estado
./mediatel-linux-1.0.9.AppImage canales
./mediatel-linux-1.0.9.AppImage crear-wdcat --canal 2
./mediatel-linux-1.0.9.AppImage subir pelicula.mp4 --canal 2
./mediatel-linux-1.0.9.AppImage sincronizar --canal 1
```

Android equivalente: 1.0.8 (cliente TDLib cerrado/en error se
reinicia una vez en vez de pedir sesión en bucle).

## Versión 1.0.6

- **Canal nuevo sin `wdcat.bin`**: no da error ni bloquea. Al
  añadirlo o entrar se crea el catálogo vacío; sincronizar y
  subir lo van llenando. En terminal, `subir` y el nuevo
  `sincronizar` a un canal nuevo crean el wdcat igual.
- **Sesión compartida gráfica/terminal**: datos fijos en
  `~/.config/mediatel` (o `$XDG_CONFIG_HOME/mediatel`), lance la
  AppImage desde donde se lance, con migración desde la carpeta
  anterior. Nuevos comandos `estado` e `iniciar-sesion` (código y
  2FA en la propia terminal); si falta sesión al subir y hay
  api/teléfono, se inicia ahí mismo. Ayuda con ejemplos, progreso
  por archivo/trozo/porcentaje y errores con la solución.
- **Copia `mediatel.mediatel`** en lugar de `.wdfotos` en el
  nombre visible; por dentro el mismo formato compatible
  (`app:"wdFotos"`), e importa igual las copias `.wdfotos`.
  Android equivalente: 1.0.7.
- **Barra de progreso de subida** en gráfica y terminal: archivo
  actual, trozos subidos/total, porcentaje, velocidad y tiempo
  estimado cuando es fiable, sin bloquear la interfaz.
- **Botón «Crear wdcat vacío»** en Ajustes por canal, con
  confirmación, y comando `crear-wdcat --canal N` en terminal.
  Script Python `desktop/tools/crear-wdcat.py` (copia también en
  Dropbox `/dropbox/skills/crear-wdcat.py`): lee la misma
  configuración `~/.config/mediatel/settings.json` para listar
  canales y delega en la AppImage, que tiene la sesión guardada:

```sh
python3 crear-wdcat.py --listar
python3 crear-wdcat.py --canal 2
MEDIATEL_CANAL="Videoclips" python3 crear-wdcat.py
./mediatel-linux-1.0.9.AppImage crear-wdcat --canal 1
```

## Versión 1.0.5

- **Compatibilidad cruzada con Android arreglada**: el cifrado era
  idéntico, pero Linux guardaba en `wdcat.bin` el id de mensaje
  del servidor a secas (teleproto) mientras Android/ytdltel
  guardan el id de TDLib (id del servidor << 20). Un vídeo subido
  desde un lado no se encontraba en el otro, aunque las portadas
  se veían en ambos. Ahora Linux guarda el id de TDLib como el
  resto y al leer acepta ambos, así que los vídeos ya subidos
  desde Linux ≤ 1.0.4 y desde Android quedan legibles en los dos
  sin resubir nada. Android equivalente: 1.0.6.

## Vía elegida y por qué

**Electron + teleproto + electron-builder**, como wdTube:

- teleproto es el fork mantenido de GramJS: cliente MTProto de
  Telegram en JavaScript puro, sin módulos nativos que compilar en
  Actions ni librería TDLib que empaquetar por arquitectura.
- Descarga por rangos (`iterDownload` con offset/limit), necesaria
  para reproducir en streaming por trozos cifrados sin bajar el
  archivo entero, igual que en Android.
- electron-builder genera la AppImage x64 en un runner Linux normal
  y el reproductor es el de Chromium, con pantalla completa real.

La contrapartida: la sesión de Linux es MTProto propia, no la
sesión TDLib de Android. Al importar la copia `.wdfotos` se aplican
cuenta, canales, contraseñas y ajustes, y la primera vez pide el
código de Telegram una vez; los `tdlib/**` de la copia se conservan
tal cual y se reexportan, para que la copia siga sirviendo en
Android sin perder su sesión.

## Qué hace

- Inicio con los canales guardados como carteles (portada y nº de
  archivos); al tocar uno, su galería desde `wdcat.bin`, fusionada
  con el catálogo local como en Android.
- Vistas Carátula (solo imagen), Galería (cuadraditos con título
  dentro), Lista y Tarjeta; ★ favoritos, ⇅ ordenar, 🔍 buscar y
  todo lo demás en ⋮: Subir, Seleccionar, Vista, Tipo
  (Vídeo/Imagen/Audio/Archivos/Todo), Listas, Sincronizar,
  «La primera imagen es la portada» y Completar portadas.
- Reproducción en streaming por trozos, cifrado (WDF2/WDF1) y sin
  cifrar, con seek, continuar viendo y pantalla completa ⛶.
  Servidor local solo en 127.0.0.1 con rangos HTTP.
- Subida de cualquier archivo con troceo configurable (MB),
  cifrado AES-256-GCM igual que ytdltel, preview primero y portada
  capturada en el segundo configurado (30 por defecto).
- Ajustes: cuenta Telegram (api_id, api_hash, teléfono, código,
  2FA, bot de respaldo), canales guardados con nombre propio, tipo
  de archivos y contraseña propia por canal (sin ella manda la
  general), cifrado, troceo, segundo de captura y copia wdcat en
  WebDAV con restauración.
- Importar/exportar copia cifrada `.wdfotos` compatible en ambos
  sentidos con ytdltel, wdFotos y mediatel Android (mismo WDF1,
  `meta.json` `app:"wdFotos"`, histórico y claves `mediatel_*`).
- Descargar, descargar grupo en su carpeta con portada, listas,
  favoritos, cambiar título, etiquetas, completar portadas y
  borrado múltiple actualizando el wdcat una sola vez.
- Sin telemetría, sin comprobación de actualizaciones y sin
  servidor del desarrollador: solo Telegram y el WebDAV que
  configure el usuario. Secretos en `settings.json` con permisos 0600, en el mismo
  formato para gráfica y terminal/SSH.

## Terminal (CLI), versión 1.0.2

Sin abrir la interfaz gráfica, desde un terminal:

```sh
./mediatel-linux-1.0.9.AppImage canales
./mediatel-linux-1.0.9.AppImage subir pelicula.mp4 --canal 2
./mediatel-linux-1.0.9.AppImage subir *.mp4 --canal "Videoclips"
MEDIATEL_CANAL=2 ./mediatel-linux-1.0.9.AppImage subir video.mp4
ffmpeg -i entrada.mkv -c copy salida.mp4 && \
  ./mediatel-linux-1.0.9.AppImage subir salida.mp4 --canal 1
./mediatel-linux-1.0.9.AppImage ayuda
```

- `canales` lista número, nombre e id de los canales guardados.
- `--canal` es obligatorio si hay varios canales (si solo hay uno
  puede omitirse) y acepta el número de esa lista, el nombre
  visible, el nombre original o el id; si un nombre coincide con
  varios, da error listando los candidatos con su id.
- La subida hace exactamente lo mismo que la interfaz: preview
  primero, troceo configurable, cifrado con la contraseña del
  canal o la general, portada capturada en el segundo configurado
  (30 por defecto, con FFmpeg si está instalado; sin FFmpeg sube
  sin portada y avisa, no hay que instalar nada), ficha en el
  `wdcat.bin` del canal y copia en WebDAV si está configurada.
- Opciones: `--troceo-mb N`, `--segundo-captura N`, `--sin-cifrar`,
  `--cifrar`, `--clave-acceso` para canales protegidos, y las
  variables equivalentes `MEDIATEL_CANAL`, `MEDIATEL_TROCEO_MB`,
  `MEDIATEL_SEGUNDO_CAPTURA`, `MEDIATEL_SIN_CIFRAR=1`,
  `MEDIATEL_CLAVE_ACCESO`.
- Usa la sesión y los ajustes ya guardados por la aplicación
  gráfica (mismo directorio de datos). Si falta sesión o canal,
  error claro y código de salida 3; 0 bien, 1 fallo de subida,
  2 uso incorrecto. Por SSH y en cron funciona sin pantalla:
  la terminal no inicializa X11.

## Versión 1.0.1

Canal protegido con contraseña de acceso: en Ajustes, por canal,
«Proteger con contraseña de acceso»; en inicio se ve sin imagen,
con candado, y pide la contraseña al entrar. Independiente de la
de cifrado, guardada solo como verificador PBKDF2 con sal y en la
copia `.wdfotos` como clave extra dentro del cifrado. Ojo 👁/🙈 en
los campos de contraseña para mostrar u ocultar lo escrito.

## Reproducción, versión 1.0.4

La 1.0.3 seguía sin reproducir en el Arch de Ángel un vídeo que en
Android sí se reproduce. Causa probable encontrada: en muchos MP4
el `moov` con el códec va **al final** del archivo, y la detección
solo miraba el primer mega, así que un HEVC pasaba por desconocido
y el play interno no hacía nada. Ahora se mira cabeza **y cola**.

Además, la reproducción ya no depende de buscar botones: al dar
play, si el códec no es reproducible dentro (HEVC y compañía) o el
reproductor interno falla o se queda cargando unos segundos, se
**abre automáticamente el reproductor externo** (mpv, VLC,
Celluloid, Totem o ffplay) servido por rangos locales, avisando en
pantalla qué códec es y por qué. Si no hay ninguno instalado, se
dice el comando para Arch: `sudo pacman -S mpv`.

Botón **🩺 Diagnóstico** en el reproductor y en el menú ⋮ del
canal: códec detectado, estado de sesión, reproductores externos
encontrados, último error del servidor local y del reproductor y
últimos rangos pedidos, copiable para pasarlo si algo falla.

## Reproducción, versión 1.0.3

El servidor local de rangos acota cada respuesta a 4 MiB y aborta
la descarga de Telegram en cuanto el reproductor cierra un rango
(antes seguía descargando el archivo entero y el play no
arrancaba). Si Telegram o el descifrado fallan, se avisa en
pantalla en vez de quedarse esperando.

Códecs del reproductor interno (Chromium de Electron): H.264/AAC,
VP8/VP9, AV1, Opus/Vorbis, FLAC y MP3. **HEVC (H.265), MPEG-2/4,
AC-3 y DTS no se reproducen dentro**: la aplicación detecta el
códec en la cabecera del archivo, lo dice en pantalla y ofrece el
botón 🖥 (también en el menú de cada archivo) para abrirlo con el
reproductor externo del sistema —mpv, VLC, Celluloid, Totem o
ffplay, el primero que exista—, servido por el mismo servidor
local por rangos, descifrando al vuelo sin bajar el archivo entero.

## Compilación

```sh
cd desktop
npm ci
npm test
npm run dist   # dist/mediatel-linux-1.0.9.AppImage
```

En GitHub Actions lo hace `.github/workflows/appimage.yml`:
pruebas de formato, compilación de la AppImage y publicación en la
Release `appimage-latest` como `mediatel-linux-<versión>.AppImage`.

Para ejecutarla en Arch: `chmod +x mediatel-linux-1.0.9.AppImage` y
doble clic o `./mediatel-linux-1.0.9.AppImage`.

Autor: Ángel
