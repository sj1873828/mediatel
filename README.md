# mediatel

Aplicación Android de canales de Telegram con galería multimedia, en el
aspecto de wdmedia: al abrir se muestran los **canales seleccionados en
Ajustes** como tarjetas con imagen, en lugar de series o películas. Al
tocar un canal se abre su galería de archivos como la pestaña Telegram
de ytdltel.

Autor: Ángel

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

## Compilación

GitHub Actions (`.github/workflows/android-apk.yml`) compila la APK
release, la sube como artefacto y la publica en la Release
`apk-latest` como `mediatel-<versión>.apk`. Firma temporal de depuración:
puede pedir desinstalar una versión anterior firmada con otra clave.

Autor: Ángel
