# mediatel Tauri (prueba)

Versión Linux de mediatel con Tauri 2 + Rust (grammers para
MTProto), como prueba frente a la versión Electron de
`../desktop/`. Comparte la misma configuración y datos:
`~/.config/mediatel/settings.json` y `catalog-<chatId>.json`,
con los secretos en `sec_*` b64: y la sesión en el mismo formato
StringSession de teleproto (se convierte a grammers al conectar
y se vuelve a escribir igual, sin romper el archivo de Electron;
si un secreto sigue en `enc:` del llavero antiguo, no se pisa).

## Qué hace

- Canales como tarjetas, galería Carátula/Galería/Lista/Tarjeta,
  ★/⇅/🔍 visibles y el resto en ⋮, canal Multimedia con grupos,
  bloqueo de acceso por canal, favoritos, búsqueda y orden.
- `wdcat.bin` cifrado en el propio canal (crear si falta al
  entrar, «Actualizar» releyendo el remoto, copia WebDAV).
- Subida con troceo configurable, cifrado WDF1/WDF2 o en claro,
  preview primero, portada y progreso con velocidad/ETA;
  sincronizar en abierto (con primera imagen como portada),
  archivos muertos, borrar fichas, completar portadas.
- Streaming por rangos desde un servidor local 127.0.0.1,
  detección de códec y reproductor externo (mpv/VLC…).
- Copia `.mediatel`/`.wdfotos` cifrada (importar/exportar, con
  `tdlib/**` conservado) y backup Markdown en claro tras aviso.
- CLI sin pantalla, antes de abrir ventana: `estado`, `canales`,
  `subir`, `sincronizar`, `actualizar`, `crear-wdcat`,
  `iniciar-sesion`, `exportar-backup`, `ayuda`. Por SSH igual.
- Sin telemetría, sin analíticas, sin comprobación de
  actualizaciones y sin servidor del desarrollador: solo se
  conecta a Telegram y al WebDAV que configure el usuario.

## Estructura

- `ui/` — interfaz (misma que Electron) con `api-shim.js`, que
  expone `window.api` sobre el comando Tauri `api_call`.
- `src-tauri/src/lib.rs` — App, comandos, servidor de rangos.
- `src-tauri/src/service.rs` — canales/wdcat/subida/sincronizar.
- `src-tauri/src/telegram.rs` — grammers + conversión de sesión.
- `src-tauri/src/store.rs` — settings/catálogos compartidos.
- `src-tauri/src/crypto.rs` — WDF1/WDF2/wdcat (compatibles).
- `src-tauri/src/backup.rs`, `cli.rs`, `cover.rs`, `msgid.rs`,
  `util.rs`.

## Compilar

```sh
./make-appimage.sh
```

El script compila y empaqueta la AppImage con los procesos
auxiliares de WebKitGTK dentro (`usr/lib/webkit2gtk-4.1/`:
WebKitNetworkProcess, WebKitWebProcess, WebKitGPUProcess e
injected-bundle) y la ruta compilada de la librería parcheada a
relativa, porque la 0.1.0 moría en Arch buscando
`/usr/lib/x86_64-linux-gnu/webkit2gtk-4.1/WebKitNetworkProcess`
(ruta Debian que allí no existe). No necesita WebKitGTK del
sistema para ejecutar la gráfica; si faltara algo, avisa en
español con el comando `sudo pacman -S webkit2gtk-4.1 gtk3` en
vez de morir con SIGTRAP. Para compilar sí hacen falta las
librerías de WebKitGTK 4.1/GTK 3; la CLI no necesita pantalla.

La 0.1.1 abría en negro en Arch: los auxiliares no tenían RPATH
y WebKit los lanza sin `LD_LIBRARY_PATH`, así que no encontraban
`libicudata.so.74` del propio paquete. La 0.1.2 pone RPATH
`$ORIGIN/..` en los auxiliares (y equivalente en injected-bundle
y módulos GIO), mete el cierre recursivo de dependencias de
todo ELF del paquete (incluida `libproxy.so.1`; el stack GL/EGL
queda del anfitrión para casar con su driver mesa) y aborta el
empaquetado si queda alguna dependencia fuera del paquete que
no sea base del sistema o stack GL/EGL.

Autor: Ángel
