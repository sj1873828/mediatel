#!/bin/bash
# Autor: Ángel
# Empaqueta mediatel Tauri como AppImage que funciona también en Arch.
#
# La 0.1.0 fallaba en Arch con:
#   Unable to spawn a new child process:
#   «/usr/lib/x86_64-linux-gnu/webkit2gtk-4.1/WebKitNetworkProcess»
# porque linuxdeploy metía libwebkit2gtk pero no sus procesos
# auxiliares (WebKitNetworkProcess/WebKitWebProcess/WebKitGPUProcess),
# y la librería los busca en la ruta Debian compilada, que en Arch
# no existe (allí sería /usr/lib/webkit2gtk-4.1).
#
# Arreglo: copiar los auxiliares y el injected-bundle dentro de la
# AppImage y parchear la ruta compilada en libwebkit2gtk a una
# relativa (./usr/lib/webkit2gtk-4.1): esta WebKitGTK de release no
# honra WEBKIT_EXEC_PATH (comprobado: ni existe la cadena). La
# gráfica arranca con cwd en el AppDir para que resuelva dentro.
# También se meten los módulos GIO (TLS/proxy) con GIO_EXTRA_MODULES.
# Si aun así faltara algo, AppRun avisa en español con el comando
# pacman en vez de morir con SIGTRAP.
set -e
cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:/tmp/appimage-tools:$PATH"
export APPIMAGE_EXTRACT_AND_RUN=1

VERSION="$(grep -m1 '^version' src-tauri/Cargo.toml | cut -d'"' -f2)"
BIN="$PWD/src-tauri/target/release/mediatel-tauri"
BUILD="$HOME/workspace/mediatel-tauri-appimage-build"
APPDIR="$BUILD/AppDir"

cargo build --release --manifest-path src-tauri/Cargo.toml

rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr/bin" "$APPDIR/usr/share/applications" \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps"
cp "$BIN" "$APPDIR/usr/bin/mediatel-tauri"
cp src-tauri/icons/icon.png \
  "$APPDIR/usr/share/icons/hicolor/512x512/apps/mediatel-tauri.png"
cp src-tauri/icons/icon.png "$APPDIR/mediatel-tauri.png"
cat > "$APPDIR/usr/share/applications/mediatel-tauri.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=mediatel (Tauri)
Comment=Galería de canales de Telegram con wdcat
Exec=mediatel-tauri
Icon=mediatel-tauri
Categories=AudioVideo;Video;
Terminal=false
EOF
cp "$APPDIR/usr/share/applications/mediatel-tauri.desktop" \
  "$APPDIR/mediatel-tauri.desktop"

# linuxdeploy con plugin GTK: librerías GTK/WebKit dentro.
# Sin --output appimage: primero completamos el AppDir a mano.
DEPLOY_GTK_VERSION=3 linuxdeploy --appdir "$APPDIR" \
  --executable "$APPDIR/usr/bin/mediatel-tauri" \
  --desktop-file "$APPDIR/usr/share/applications/mediatel-tauri.desktop" \
  --icon-file "$APPDIR/usr/share/icons/hicolor/512x512/apps/mediatel-tauri.png" \
  --plugin gtk

# Procesos auxiliares de WebKitGTK de la misma versión que la
# librería empaquetada (los del sistema de compilación).
WK_SRC=""
for d in /usr/lib/x86_64-linux-gnu/webkit2gtk-4.1 \
         /usr/lib/webkit2gtk-4.1 /usr/lib64/webkit2gtk-4.1; do
  [ -x "$d/WebKitNetworkProcess" ] && WK_SRC="$d" && break
done
[ -n "$WK_SRC" ] || { echo "No encuentro WebKitNetworkProcess" >&2; exit 1; }
mkdir -p "$APPDIR/usr/lib/webkit2gtk-4.1/injected-bundle"
for p in WebKitNetworkProcess WebKitWebProcess WebKitGPUProcess; do
  cp "$WK_SRC/$p" "$APPDIR/usr/lib/webkit2gtk-4.1/$p"
done
cp "$WK_SRC"/injected-bundle/*.so \
  "$APPDIR/usr/lib/webkit2gtk-4.1/injected-bundle/"

# Parchear la ruta Debian compilada en la librería empaquetada.
python3 - "$APPDIR/usr/lib/libwebkit2gtk-4.1.so.0" <<'PYEOF'
import pathlib, sys
p = pathlib.Path(sys.argv[1]); data = p.read_bytes()
for old, new in [
    (b"/usr/lib/x86_64-linux-gnu/webkit2gtk-4.1/injected-bundle/",
     b"./usr/lib/webkit2gtk-4.1/injected-bundle/"),
    (b"/usr/lib/x86_64-linux-gnu/webkit2gtk-4.1",
     b"./usr/lib/webkit2gtk-4.1")]:
    assert data.count(old) == 1, (old, data.count(old))
    data = data.replace(old, new + b"\0" * (len(old) - len(new)))
p.write_bytes(data)
print("libwebkit2gtk parcheada a ruta relativa")
PYEOF

# Módulos GIO (TLS para libsoup, proxy, dconf) dentro del paquete.
for d in /usr/lib/x86_64-linux-gnu/gio/modules /usr/lib/gio/modules; do
  if [ -d "$d" ]; then
    mkdir -p "$APPDIR/usr/lib/gio/modules"
    cp "$d"/*.so "$APPDIR/usr/lib/gio/modules/" 2>/dev/null || true
    break
  fi
done

# Hook propio: rutas relativas al AppDir y aviso claro si falta algo.
mkdir -p "$APPDIR/apprun-hooks"
cat > "$APPDIR/apprun-hooks/mediatel-webkit.sh" <<'EOF'
# Autor: Ángel — WebKitGTK dentro de la AppImage, también en Arch.
export APPDIR="${APPDIR:-"$(dirname "$(realpath "$0")")"}"
export WEBKIT_EXEC_PATH="$APPDIR/usr/lib/webkit2gtk-4.1"
export WEBKIT_INJECTED_BUNDLE_PATH="$APPDIR/usr/lib/webkit2gtk-4.1/injected-bundle"
export GIO_EXTRA_MODULES="$APPDIR/usr/lib/gio/modules"
export WEBKIT_DISABLE_DMABUF_RENDERER="${WEBKIT_DISABLE_DMABUF_RENDERER:-1}"
# Los módulos GTK del sistema (xapp, canberra) no existen en Arch:
# que no intente cargarlos.
export GTK_MODULES=""
case " $* " in
  *" estado "*|*" canales "*|*" subir "*|*" sincronizar "*|\
  *" actualizar "*|*" crear-wdcat "*|*" iniciar-sesion "*|\
  *" exportar-backup "*|*" ayuda "*|*" --help "*|*" -h "*)
    ;; # CLI: no necesita pantalla ni WebKit
  *)
    if [ ! -x "$WEBKIT_EXEC_PATH/WebKitNetworkProcess" ]; then
      echo "mediatel: falta WebKitGTK dentro del paquete." >&2
      echo "En Arch instálalo con: sudo pacman -S webkit2gtk-4.1 gtk3" >&2
      exit 3
    fi
    if [ -z "$DISPLAY" ] && [ -z "$WAYLAND_DISPLAY" ]; then
      echo "mediatel: no hay pantalla (¿SSH?). La ventana necesita" >&2
      echo "escritorio; por terminal usa: estado, canales, subir," >&2
      echo "sincronizar, actualizar, crear-wdcat, ayuda." >&2
      exit 3
    fi
    # La ruta de auxiliares parcheada es relativa al AppDir.
    cd "$APPDIR" || exit 3
    ;;
esac
EOF
# AppRun debe cargar también nuestro hook.
sed -i 's#source "$this_dir"/apprun-hooks/"linuxdeploy-plugin-gtk.sh"#source "$this_dir"/apprun-hooks/"linuxdeploy-plugin-gtk.sh"\nsource "$this_dir"/apprun-hooks/"mediatel-webkit.sh" "$@"#' \
  "$APPDIR/AppRun"
grep -q mediatel-webkit "$APPDIR/AppRun"

mkdir -p "$BUILD"
chmod -R a+rX "$APPDIR"
ARCH=x86_64 appimagetool "$APPDIR" \
  "$BUILD/mediatel-tauri-$VERSION.AppImage"
ls -la "$BUILD/mediatel-tauri-$VERSION.AppImage"
