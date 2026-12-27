#!/usr/bin/env python3
"""Crear el wdcat.bin vacío de un canal de mediatel desde terminal.

Lee los mismos archivos de configuración que la AppImage
(~/.config/mediatel/settings.json, o $XDG_CONFIG_HOME/mediatel, o
$MEDIATEL_DATOS) para listar los canales guardados, y delega la
creación en la propia AppImage (`crear-wdcat`), que es quien tiene
la sesión de Telegram guardada y descifra los secretos con el
llavero del sistema. Así el script no toca contraseñas ni sesión.

Ejemplos:
  python3 crear-wdcat.py --listar
  python3 crear-wdcat.py --canal 2
  python3 crear-wdcat.py --canal "Videoclips"
  MEDIATEL_CANAL=2 python3 crear-wdcat.py
  python3 crear-wdcat.py --canal 1 --appimage ~/mediatel-linux-1.0.6.AppImage

Si el canal ya tiene wdcat.bin, no lo pisa y lo dice.
Autor: Ángel
"""
import argparse
import glob
import json
import os
import subprocess
import sys


def datos_dir():
    if os.environ.get("MEDIATEL_DATOS"):
        return os.environ["MEDIATEL_DATOS"]
    config = os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config")
    return os.path.join(config, "mediatel")


def canales():
    ruta = os.path.join(datos_dir(), "settings.json")
    if not os.path.exists(ruta):
        print(f"No hay configuración en {ruta}.", file=sys.stderr)
        print("Solución: abre mediatel una vez o importa tu copia mediatel en Ajustes.",
              file=sys.stderr)
        return None
    with open(ruta, encoding="utf-8") as f:
        return json.load(f).get("channels") or []


def nombre(c):
    return c.get("customName") or c.get("title") or str(c.get("chatId"))


def buscar_appimage(explicita):
    if explicita:
        return explicita
    if os.environ.get("MEDIATEL_APPIMAGE"):
        return os.environ["MEDIATEL_APPIMAGE"]
    candidatas = []
    for patron in ("./mediatel-linux-*.AppImage",
                   os.path.expanduser("~/mediatel-linux-*.AppImage"),
                   os.path.expanduser("~/Descargas/mediatel-linux-*.AppImage"),
                   os.path.expanduser("~/Downloads/mediatel-linux-*.AppImage")):
        candidatas += glob.glob(patron)
    if candidatas:
        return max(candidatas, key=os.path.getmtime)
    return None


def main():
    ap = argparse.ArgumentParser(
        description="Crea el wdcat.bin vacío de un canal de mediatel si no existe.")
    ap.add_argument("--canal", default=os.environ.get("MEDIATEL_CANAL", ""),
                    help="número, nombre o id del canal (ver --listar)")
    ap.add_argument("--listar", action="store_true", help="lista los canales guardados")
    ap.add_argument("--appimage", default="",
                    help="ruta de la AppImage de mediatel (o MEDIATEL_APPIMAGE)")
    args = ap.parse_args()

    lista = canales()
    if lista is None:
        return 3
    if args.listar:
        if not lista:
            print("No hay canales guardados. Añádelos en Ajustes de mediatel.")
            return 3
        for i, c in enumerate(lista, 1):
            extra = f" (original: {c['title']})" if c.get("customName") and c["customName"] != c.get("title") else ""
            print(f"{i}. {'★ ' if i == 1 else ''}{nombre(c)}{extra} — id {c.get('chatId')}")
        return 0
    if not lista:
        print("No hay canales guardados. Añádelos en Ajustes de mediatel.", file=sys.stderr)
        return 3
    canal = args.canal
    if not canal:
        if len(lista) == 1:
            canal = "1"
        else:
            print("Hay varios canales: indica cuál con --canal <número|nombre|id>.",
                  file=sys.stderr)
            print("Lista con: python3 crear-wdcat.py --listar", file=sys.stderr)
            return 3
    appimage = buscar_appimage(args.appimage)
    if not appimage or not os.path.exists(appimage):
        print("No encuentro la AppImage de mediatel.", file=sys.stderr)
        print("Solución: --appimage ~/mediatel-linux-1.0.6.AppImage "
              "o MEDIATEL_APPIMAGE=/ruta/a/la.AppImage", file=sys.stderr)
        return 3
    # La AppImage usa la misma configuración y sesión guardadas.
    return subprocess.call([os.path.abspath(appimage), "crear-wdcat",
                            "--canal", str(canal)])


if __name__ == "__main__":
    sys.exit(main())
