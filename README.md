# mediatel

Aplicación Android de canales de Telegram con galería multimedia, en el
aspecto de wdmedia: al abrir se muestran los **canales seleccionados en
Ajustes** como tarjetas con imagen, en lugar de series o películas. Al
tocar un canal se abre su galería de archivos como la pestaña Telegram
de ytdltel.

Autor: Ángel

## Versión 1.0.9

- **«Actualizar» en el ⋮ del canal**: relee `wdcat.bin` remoto
  ignorando la caché local (p. ej. tras subir desde otro
  dispositivo), fusiona sin perder favoritos ni posición,
  repinta la galería y dice cuántas fichas hay y cuántas son
  nuevas. Si no hay wdcat o no descifra con la contraseña,
  avisa con claridad y la galería local queda intacta.
  Linux equivalente: 1.0.8, también con comando `actualizar`
  en terminal.

## Versión 1.0.8

- Cliente TDLib cerrado o en error con sesión guardada se
  reinicia una vez al comprobar la sesión, en vez de pedir
  iniciar sesión en bucle al subir a un canal nuevo.
  Linux equivalente: 1.0.7, con terminal por SSH sin pantalla.

## Versión 1.0.7

- **Canal nuevo sin `wdcat.bin`**: ya no da error ni es un
  impedimento. Al añadir o entrar en el canal se crea el catálogo
  vacío, y al sincronizar o subir archivos se va modificando.
- **Copia `mediatel.mediatel`**: el archivo exportado se llama e
  identifica como mediatel (`.mediatel`) en lugar de `.wdfotos`.
  Por dentro sigue el mismo formato (WDF1, `meta.json` con
  `app:"wdFotos"`, histórico y sesión), así que se sigue pudiendo
  importar en ytdltel/wdFotos, y mediatel importa igual las copias
  antiguas `.wdfotos`. Linux equivalente: 1.0.6.
- **Botón «Crear wdcat vacío»** en Ajustes, en la tarjeta de cada
  canal, con confirmación: lo crea solo si no existe; si ya hay
  uno, no lo pisa y lo dice.

## Versión 1.0.6

- **Compatibilidad cruzada con Linux arreglada**: el cifrado era
  idéntico, pero cada lado guardaba el identificador de mensaje
  en otra escala en `wdcat.bin`. Android/ytdltel guardan el id de
  TDLib (id del servidor << 20) y Linux guardaba el id del
  servidor a secas, así que un vídeo subido desde un dispositivo
  no se encontraba en el otro, aunque las portadas —que van
  dentro de wdcat— se veían en ambos. Ahora el formato común es
  el id de TDLib y ambos lectores aceptan también los ids
  heredados de Linux ≤ 1.0.4, normalizándolos al leer: los
  vídeos ya subidos desde cualquiera de los dos lados quedan
  legibles sin resubir nada. Linux equivalente: 1.0.5.

## Versión 1.0.5

- **Canal protegido con contraseña de acceso**: en Ajustes, en la
  tarjeta de cada canal, interruptor «Proteger este canal con
  contraseña de acceso». Si está activado, en la pantalla
  principal el canal se ve como tarjeta neutra con candado, sin
  mostrar su imagen, y al tocarlo pide la contraseña; si es
  correcta entra, si no avisa y no entra. Es independiente de la
  contraseña de cifrado (puede coincidir si el usuario quiere,
  pero son campos distintos). Nunca se guarda en claro: solo un
  verificador PBKDF2-HMAC-SHA256 con sal, cifrado con el Android
  Keystore, y en la copia `.wdfotos` viaja solo ese verificador
  como clave extra `mediatel_channel_access_<chatId>` dentro de la
  copia cifrada, que ytdltel/wdFotos ignoran.
- **Ojo 👁/🙈** a la derecha en los campos de contraseña
  (cifrado general, cifrado por canal, acceso, copia, 2FA y
  demás) para mostrar u ocultar lo escrito.
- **Reproductor externo**: en el ⋮ del canal, «Reproductor
  externo» (y en la pulsación larga de cada vídeo/audio). El
  contenido cifrado/troceado se sirve al reproductor del sistema
  desde un servidor local en `127.0.0.1` con token efímero, por
  rangos, sin descargar el archivo entero ni exponerlo fuera del
  dispositivo. Si no hay reproductor que acepte el tipo, o no
  acepta http local, se dice en pantalla.
- **Pantalla completa inmersiva revisada de raíz**: al girar a
  horizontal el sistema restauraba las barras y no se reaplicaba;
  ahora se reaplica tras la rotación, al volver a primer plano y
  cuando las barras reaparezcan, con WindowInsets y flags
  clásicos, en móvil y TV. Vídeo al 100 % sin cortinilla ni
  navegación; al salir se restauran.
- La misma función de canal protegido en Linux 1.0.1 (`desktop/`).

## Versión 1.0.4

- **Pantalla completa inmersiva real**: el vídeo ocupa el 100 %
  de la superficie en móvil y TV, sin barra de navegación
  (multitarea, inicio, atrás) ni cortinilla de notificaciones
  formando marco. Al tocar aparecen los controles del
  reproductor; las barras del sistema solo salen un momento al
  deslizar desde el borde y se ocultan solas. Al salir se
  restauran las barras.

- **Contraseña de cifrado por canal**: la general vale para todos
  los canales por igual, pero en la tarjeta de cada canal en
  Ajustes (junto al nombre y el tipo) se puede poner una
  contraseña particular; si está vacía usa la general y si tiene
  valor manda la del canal, así cinco canales pueden tener cinco
  contraseñas distintas. Se aplica a todo lo de ese canal:
  descifrar su `wdcat.bin`, reproducir y descargar sus archivos
  cifrados, subir cifrando con ella, completar portadas,
  sincronizar y su copia wdcat en WebDAV. Guardada en el Android
  Keystore como el resto; Ajustes dice «usa la contraseña
  general» o «contraseña propia» sin mostrarla. En la copia
  `.wdfotos` viajan como claves extra
  `mediatel_channel_password_<chatId>` que ytdltel/wdFotos
  ignoran al importar, sin romper la compatibilidad; la
  contraseña que trae la copia sigue siendo la general.

## Versión 1.0.3

- **Reproductor arreglado**: se veía la duración pero no reproducía.
  Cada lectura pedía la cabecera del trozo y derivaba la clave
  PBKDF2 de 120.000 iteraciones otra vez, ahogando al reproductor.
  Ahora usa el mismo lector por bloques de ytdltel: bloques de
  1 MiB con caché, ventana de descarga de TDLib con adelanto, clave
  derivada una sola vez por trozo y lector compartido entre
  aperturas. Play/pausa, seek y continuar viendo; indicador de
  carga y error visible. En **Android TV/Fire TV pantalla completa
  en horizontal** directamente; en **móvil** con cabecera y botón
  **⛶** de pantalla completa.
- **Cuatro modos de vista** en ⋮ → Vista: **Carátula** (carteles
  grandes sin texto, únicamente la imagen, como wdmedia),
  **Galería** tipo Fossify (cuadraditos solo con la imagen y el
  texto abreviado dentro, aprovechando todo el ancho), **Lista**
  (imagen de la izquierda grande, a todo el alto de su cuadrante)
  y **Tarjeta** (como estaba).

## Versión 1.0.2

- **Carátulas dentro del canal arregladas**: la galería solo miraba
  `coverSmall` y quedaba en blanco si la ficha solo traía
  `coverNormal`; ahora usa cualquiera de las dos y acepta base64 con
  saltos de línea. El wdcat remoto se **fusiona** con el catálogo
  local importado de la copia `.wdfotos` (que no trae portadas) en
  lugar de taparlo, y si wdcat no se encuentra o no se puede
  descifrar se dice en pantalla. Las portadas que falten se
  completan solas al abrir el canal desde el mensaje preview o la
  miniatura de Telegram, sin descargar los vídeos.
- **Reproducción**: tipo MIME en el reproductor, espera a la sesión
  de Telegram, error visible si algo falla y respaldo descargando
  el trozo entero si TDLib no sirve el rango. Imágenes a pantalla
  completa y audios con su portada y marca «♪ Audio».
- **Aspecto wdmedia**: barra superior limpia y rejilla de carteles
  grandes, 4 por fila en Android TV/Fire TV y 2 en móvil vertical,
  en el inicio de canales y en la galería. Visibles solo
  **★ favoritos**, **⇅ ordenar** (nombre, últimos agregados, más
  antiguos, duración, tamaño) y **🔍 lupa** que despliega el
  buscador; todo lo demás (Subir, Seleccionar, Vista, Sincronizar,
  primera imagen portada, Completar portadas, Listas y filtro
  Vídeo/Imagen/Audio/Archivos/Todo) dentro del **⋮** superior
  derecho.
- **Ajustes de canales claros**: cada canal con campo para
  **renombrarlo** (por defecto el nombre del canal; se muestra el
  nombre del usuario), selector del **tipo de archivos** que
  contiene (vídeos, imágenes, audios, archivos o todo; por defecto
  vídeos) que será el filtro al entrar, y botón **＋ Añadir canal**
  para ir agregando los que se verán en la pantalla principal.

## Versión 1.0.1

- **Copia `.wdfotos` de verdad compatible en ambos sentidos** con
  ytdltel/wdFotos: mismo contenedor (zip cifrado WDF1 con
  `meta.json` `app:"wdFotos"`, `kind:"full-backup"`,
  `wdfotos_telegram.json` y `tdlib/**`), mismas claves y conservación
  de todas las claves originales al importar para reexportar sin
  perder nada. En 1.0.0 la exportación se marcaba como
  `app:"mediatel"` y ytdltel/wdFotos la rechazaban, y la contraseña
  había que escribirla antes en un campo (vacío = contraseña de
  cifrado, vacía en una instalación nueva): ahora, igual que en
  ytdltel, primero se elige el archivo y después se pide la
  contraseña en un diálogo. Contraseña incorrecta o archivo no
  válido dan error claro en español sin tocar los ajustes actuales;
  tras importar se restaura la sesión TDLib (sin pedir código si la
  copia la trae), los canales y los ajustes, y se muestra el estado
  de la sesión.
- **Campos de texto con esquinas redondeadas** en toda la app
  (buscador, ajustes, contraseñas y diálogos), con contraste y foco
  visible en Android TV/Fire TV.

## Versión 1.0.0

- **Inicio de canales**: cada canal guardado es una tarjeta con la
  primera portada de su catálogo, su nombre y su número de archivos.
- **Ajustes → Tipo de dispositivo**: Android móvil, Android TV o
  Fire TV. En TV/Fire TV la interfaz usa tamaños grandes, foco visible
  y navegación con mando D-pad; manifiesto con leanback, banner y
  pantalla táctil no requerida. APK universal arm64 + armeabi-v7a.
- **Ajustes de Telegram de ytdltel**: cuenta propia con TDLib
  (api_id/api_hash, teléfono, código y 2FA), bot de respaldo opcional,
  canales de destino guardados (primero, segundo, tercero…; el primero
  es el de por defecto), cifrado AES-256-GCM con contraseña, tamaño de
  troceo en MB (por defecto 1), segundo de captura de preview (por
  defecto 30), copia de `wdcat.bin` en WebDAV con restauración, e
  importar/exportar la copia cifrada `.wdfotos` compatible con
  ytdltel/wdFotos (sesión TDLib, canales y ajustes).
- **Galería por canal**: buscador arriba; modos Lista, Galería y
  Tarjeta a todo el ancho estilo YouTube; barra inferior ovalada con
  Subir, Seleccionar, Vista y Sincronizar; carátula si el archivo está
  sin cifrar y preview/portada del wdcat si está cifrado; reproducción
  en streaming por trozos con seek, continuar viendo, listas de
  reproducción y favoritos, ordenar, completar portadas, aviso de
  duplicados al subir, multiselección y borrado, y pulsación larga con
  Reproducir, Descargar, Compartir, Cambiar título, Descargar
  previsualización, Favorito, Añadir a lista, Descargar grupo,
  Etiquetas y Eliminar.
- **Sincronizar en abierto**: cataloga en el wdcat los archivos sin
  cifrar del canal; con «La primera imagen es la portada», una imagen
  agrupa todo lo que viene a continuación (vídeo, audio, PDF, libros)
  hasta la siguiente portada. Descargar grupo crea su directorio en
  Descargas con la portada y sus archivos.
- **Compatibilidad total con ytdltel 1.9.2.8**: mismo `wdcat.bin`
  (cabecera `WDCAT` + JSON cifrado WDF1), mismos formatos WDF1/WDF2,
  troceo real en mensajes separados y streaming por rangos. Un canal
  preparado con ytdltel se abre en mediatel y al revés.

Sin telemetría ni servidor del desarrollador: solo se conecta a
Telegram y al WebDAV que configure el usuario. `allowBackup=false`;
credenciales en el Android Keystore.

## Especificación wdcat (formato neutro, versión 1)

- Nombre visible en el destino: `wdcat.bin`.
- Contenedor: cabecera en claro `WDCAT` (5 bytes) + 1 byte de versión
  (`1`) + 2 bytes de reserva, seguida del catálogo JSON cifrado en
  WDF1 (`WDF1` + sal 16 + nonce 12 + AES-256-GCM, AAD fija
  `wdFotos-telegram-v1`, clave PBKDF2-HMAC-SHA256 de 120.000
  iteraciones desde la contraseña de cifrado).
- JSON: `{format:"wdcat", version:1, revision:N, updatedAt:ISO,
  entries:[ficha…], playlists:[{id,name,entryIds}]}`. Manda la mayor
  revisión.
- Ficha: `id`, `title`, `artist`, `type`, `durationSec`, `size`,
  `uploadedAt`, `encrypted`, `chunkMb`, `mimeType`, `chatId`,
  `viaClient`, `format` (`PARTS`/`WDF2`/`WDF1`/null), `streaming`,
  `originalMessageId`, `previewMessageId`, `tags`, `userText`,
  `parts` ordenados (`messageId`, `fileId`, `fileUniqueId`,
  `remoteName`, `size`, `remoteSize`, `format`), portadas base64
  `coverSmall` (~320 px) y `coverNormal` (~720 px), `favorite`,
  `positionSec`, `playlists`, `groupId` y `groupTitle`.
- WDF2: cabecera de 44 bytes (`WDF2` + sal 16 + prefijo de nonce 8 +
  tamaño de bloque u32BE + tamaño en claro u64BE + 4 de reserva),
  bloques de 1 MiB AES-256-GCM con nonce `prefijo‖u32BE(i)` y AAD
  `wdFotos-telegram-v2‖cabecera44‖u64BE(i)‖u32BE(longitud)`.

## Versión Linux 1.0.1 (AppImage)

En `desktop/` está mediatel para Linux empaquetada como AppImage
(Electron + teleproto + electron-builder): canales como carteles,
galería Carátula/Galería/Lista/Tarjeta, ⋮/★/⇅/🔍, filtro por tipo,
streaming por trozos cifrado y sin cifrar a pantalla completa,
subida con troceo, sincronizar en abierto, listas, favoritos,
continuar viendo y copia `.wdfotos` compatible en ambos sentidos.
Canal protegido con contraseña de acceso y ojo en los campos de
contraseña, igual que en Android 1.0.5. La sesión de Linux es MTProto propia: al importar la copia pide el
código de Telegram una vez, y los `tdlib/**` se conservan para
reexportar sin perder la sesión Android. Detalle en
`desktop/README.md`. Actions la compila con
`.github/workflows/appimage.yml` y la publica en la Release
`appimage-latest`.

## Compilación

GitHub Actions (`.github/workflows/android-apk.yml`) compila la APK
release, la sube como artefacto y la publica en la Release
`apk-latest` como `mediatel-<versión>.apk`. Firma temporal de depuración:
puede pedir desinstalar una versión anterior firmada con otra clave.

Autor: Ángel
