#!/bin/sh
# Lanzador de mediatel Linux dentro de la AppImage. Autor: Ángel
# Los comandos de terminal van a Node puro (ELECTRON_RUN_AS_NODE),
# sin inicializar Electron/X11: funcionan por SSH sin DISPLAY.
# Sin comando se abre la gráfica, y sin pantalla se avisa en
# español en vez de soltar el error de Chromium.
DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BIN="$DIR/mediatel-bin"
for arg in "$@"; do
  case "$arg" in
    --no-sandbox|--ozone-platform=*|--disable-gpu) continue ;;
    subir|canales|estado|iniciar-sesion|sincronizar|actualizar|crear-wdcat|exportar-backup|ayuda|help|version|--help|-h|--version|-v)
      # AppRun puede anteponer --no-sandbox: fuera antes de la CLI
      shift_count=0
      for a in "$@"; do case "$a" in --no-sandbox|--disable-gpu) shift_count=$((shift_count+1));; *) break;; esac; done
      while [ "$shift_count" -gt 0 ]; do shift; shift_count=$((shift_count-1)); done
      ELECTRON_RUN_AS_NODE=1 exec "$BIN" "$DIR/resources/app.asar/cli-main.js" "$@"
      ;;
    *) break ;;
  esac
done
if [ -z "$DISPLAY" ] && [ -z "$WAYLAND_DISPLAY" ]; then
  echo "mediatel: no hay pantalla gráfica (DISPLAY vacío, p. ej. por SSH)." >&2
  echo "Usa los comandos de terminal, que no necesitan pantalla:" >&2
  echo "  ./mediatel-linux-1.0.12.AppImage estado" >&2
  echo "  ./mediatel-linux-1.0.12.AppImage canales" >&2
  echo "  ./mediatel-linux-1.0.12.AppImage subir video.mp4 --canal 1" >&2
  echo "  ./mediatel-linux-1.0.12.AppImage ayuda" >&2
  exit 3
fi
exec "$BIN" "$@"
