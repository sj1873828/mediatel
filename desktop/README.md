# mediatel para Linux (AppImage)

Aplicación de escritorio de mediatel empaquetada como AppImage: la
misma experiencia que en Android TV, con los canales de Telegram
como carteles y la galería de cada canal desde su `wdcat.bin`.

Autor: Ángel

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
  configure el usuario. Secretos cifrados con el llavero del
  sistema (safeStorage) cuando está disponible.

## Versión 1.0.1

Canal protegido con contraseña de acceso: en Ajustes, por canal,
«Proteger con contraseña de acceso»; en inicio se ve sin imagen,
con candado, y pide la contraseña al entrar. Independiente de la
de cifrado, guardada solo como verificador PBKDF2 con sal y en la
copia `.wdfotos` como clave extra dentro del cifrado. Ojo 👁/🙈 en
los campos de contraseña para mostrar u ocultar lo escrito.

## Compilación

```sh
cd desktop
npm ci
npm test
npm run dist   # dist/mediatel-linux-1.0.1.AppImage
```

En GitHub Actions lo hace `.github/workflows/appimage.yml`:
pruebas de formato, compilación de la AppImage y publicación en la
Release `appimage-latest` como `mediatel-linux-<versión>.AppImage`.

Para ejecutarla en Arch: `chmod +x mediatel-linux-1.0.1.AppImage` y
doble clic o `./mediatel-linux-1.0.1.AppImage`.

Autor: Ángel
