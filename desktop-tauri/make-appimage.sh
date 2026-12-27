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
#
# La 0.1.1 abría en negro en Arch:
#   WebKitNetworkProcess: error while loading shared libraries:
#   libicudata.so.74: cannot open shared object file
# ICU 74 sí iba dentro, pero los auxiliares copiados a mano no
# tenían RPATH y WebKit los lanza sin LD_LIBRARY_PATH, así que no
# encontraban ninguna librería del paquete que no estuviera en el
# sistema (en Arch, ICU es más nueva). Arreglo 0.1.2: RPATH
# $ORIGIN/.. en los auxiliares (y equivalente en injected-bundle
# y módulos GIO), cierre recursivo de dependencias de todo ELF
# del paquete (incluida libproxy.so.1, que linuxdeploy excluye;
# el stack GL/EGL queda del anfitrión para casar con su driver
# mesa) y verificación final: si queda una dependencia fuera
# del paquete que no sea base/GL, el empaquetado aborta.
# Requiere en el sistema de compilación: patchelf y libproxy1v5
# (o equivalentes).
set -e
cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:/tmp/appimage-tools:/tmp/appimage-tools/bin:$PATH"
command -v patchelf >/dev/null || {
  echo "Falta patchelf (https://github.com/NixOS/patchelf)" >&2; exit 1; }
export APPIMAGE_EXTRACT_AND_RUN=1

VERSION="$(grep -m1 '^version' src-tauri/Cargo.toml | cut -d'"' -f2)"
BIN="$PWD/src-tauri/target/release/mediatel-tauri"
BUILD="$HOME/workspace/mediatel-tauri-appimage-build"
APPDIR="$BUILD/AppDir"

# Enlaces de desarrollo (libgtk-3.so -> libgtk-3.so.0) si el
# sistema solo trae las librerías de ejecución, sin paquetes -dev.
DEVLIBS="/tmp/mediatel-devlibs"
mkdir -p "$DEVLIBS"
for f in /usr/lib/x86_64-linux-gnu/*.so.* /usr/lib/*.so.*; do
  [ -e "$f" ] || continue
  b="$(basename "$f")"; base="${b%%.so.*}.so"
  [ -e "$DEVLIBS/$base" ] || ln -s "$f" "$DEVLIBS/$base"
done
export LIBRARY_PATH="$DEVLIBS${LIBRARY_PATH:+:$LIBRARY_PATH}"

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
    if data.count(old) == 0 and new in data:
        continue  # ya parcheada (p. ej. librería reutilizada)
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

# RPATH para lo copiado a mano: WebKit lanza los auxiliares sin
# LD_LIBRARY_PATH, así que deben encontrar usr/lib por sí mismos.
for p in WebKitNetworkProcess WebKitWebProcess WebKitGPUProcess; do
  patchelf --set-rpath '$ORIGIN/..' \
    "$APPDIR/usr/lib/webkit2gtk-4.1/$p"
done
for so in "$APPDIR"/usr/lib/webkit2gtk-4.1/injected-bundle/*.so \
          "$APPDIR"/usr/lib/gio/modules/*.so; do
  [ -f "$so" ] && patchelf --set-rpath '$ORIGIN/../..' "$so"
done

# Cierre recursivo de dependencias: todo ELF del paquete (binario,
# auxiliares, injected-bundle, módulos GIO y librerías) debe
# resolver solo con usr/lib más la base del sistema (glibc y
# compañía, que nunca se empaquetan). No basta mirar «not found»:
# en el sistema de compilación libEGL/libproxy pueden existir y
# en Arch no, así que se copia toda dependencia que resuelva
# fuera del paquete y no sea de la base, hasta cerrar.
es_elf() { head -c4 "$1" 2>/dev/null | grep -q "$(printf '\177ELF')"; }
es_base() {
  case "$1" in
    libc.so.*|libm.so.*|libdl.so.*|libpthread.so.*|librt.so.*|\
    libresolv.so.*|libutil.so.*|libnss_*.so.*|libanl.so.*|\
    libstdc++.so.*|libgcc_s.so.*|ld-linux*.so.*|linux-vdso.so.*)
      return 0 ;;
    # Stack GL/EGL del anfitrión: debe casar con el driver/vendor
    # mesa del sistema (en Arch lo pone mesa); empaquetar el
    # dispatch glvnd sin vendor aborta con EGL_BAD_PARAMETER.
    libEGL.so.*|libGL.so.*|libGLX.so.*|libGLdispatch.so.*|\
    libgbm.so.*|libdrm.so.*)
      return 0 ;;
    *) return 1 ;;
  esac
}
buscar_lib() {
  for d in /usr/lib/x86_64-linux-gnu /lib/x86_64-linux-gnu \
           /usr/lib /usr/lib64 /lib64; do
    [ -e "$d/$1" ] && { echo "$d/$1"; return 0; }
    # p. ej. libpxbackend-1.0.so vive en .../libproxy/
    for f in "$d"/*/"$1"; do
      [ -e "$f" ] && { echo "$f"; return 0; }
    done
  done
  return 1
}
for ronda in 1 2 3 4 5 6 7 8; do
  faltan=""
  while IFS= read -r -d '' f; do
    es_elf "$f" || continue
    while read -r lib ruta; do
      [ -n "$lib" ] || continue
      es_base "$lib" && continue
      case "$ruta" in "$APPDIR"/*) continue ;; esac
      case " $faltan " in *" $lib "*) ;; *) faltan="$faltan $lib";; esac
    done < <(LD_LIBRARY_PATH="$APPDIR/usr/lib" ldd "$f" 2>/dev/null \
               | awk '/not found/ {print $1, "FALTA"}
                      /=> \// {print $1, $3}')
  done < <(find "$APPDIR/usr" -type f -print0)
  [ -z "$faltan" ] && break
  echo "Dependencias fuera del paquete (ronda $ronda):$faltan"
  for lib in $faltan; do
    if src="$(buscar_lib "$lib")"; then
      cp -L "$src" "$APPDIR/usr/lib/$lib"
      patchelf --set-rpath '$ORIGIN' "$APPDIR/usr/lib/$lib" || true
      echo "  dentro: $lib (de $src)"
    else
      echo "No encuentro $lib en el sistema de compilación." >&2
      echo "Instala el paquete que la trae (p. ej. libegl1," >&2
      echo "libproxy1v5) y repite." >&2
      exit 1
    fi
  done
done

# Verificación final: ningún «not found» y ninguna dependencia
# fuera del paquete salvo la base del sistema. Si queda alguna,
# no se genera la AppImage.
errores=0
while IFS= read -r -d '' f; do
  es_elf "$f" || continue
  while read -r lib ruta; do
    [ -n "$lib" ] || continue
    es_base "$lib" && continue
    case "$ruta" in
      "$APPDIR"/*) ;;
      *) echo "FUERA DEL PAQUETE en $f: $lib -> $ruta" >&2
         errores=1 ;;
    esac
  done < <(LD_LIBRARY_PATH="$APPDIR/usr/lib" ldd "$f" 2>/dev/null \
             | awk '/not found/ {print $1, "FALTA"}
                    /=> \// {print $1, $3}')
done < <(find "$APPDIR/usr" -type f -print0)
[ "$errores" = 0 ] || { echo "Empaquetado abortado." >&2; exit 1; }
echo "Verificación: ningún «not found» ni dependencia fuera del paquete (salvo glibc/base y stack GL/EGL del anfitrión) en binario, auxiliares ni librerías"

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
