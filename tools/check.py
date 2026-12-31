"""Non-installing inventory. No hardware commands unless --adb is given."""
import argparse
import collections
import os
import pathlib
import platform
import shutil
import subprocess
import sys

def adb_states(raw):
    counts = collections.Counter()
    for line in raw.splitlines():
        bits = line.split()
        if len(bits) > 1 and bits[1] in ("device", "offline", "unauthorized", "recovery", "sideload", "bootloader"):
            counts[bits[1]] += 1
    return dict(counts)

def find_adb():
    exe = "adb.exe" if os.name == "nt" else "adb"
    for var in ["ANDROID_HOME", "ANDROID_SDK_ROOT", "LOCALAPPDATA"]:
        root = os.environ.get(var)
        if not root:
            continue
        sdk = pathlib.Path(root)
        if var == "LOCALAPPDATA":
            sdk = sdk / "Android" / "Sdk"
        file = sdk / "platform-tools" / exe
        if file.is_file() and file.is_absolute():
            return str(file)
    return shutil.which(exe)

def main():
    parser = argparse.ArgumentParser(description="Microduck – kurze lokale Werkzeugübersicht ohne Installation")
    parser.add_argument("--adb", action="store_true", help="ADB starten und Verbindungen zählen")
    options = parser.parse_args()
    print("System", platform.system(), platform.release(), "Prozess", platform.machine())
    if os.name == "nt":
        print("Windows-Architektur laut Umgebung",os.environ.get("PROCESSOR_ARCHITEW6432") or os.environ.get("PROCESSOR_ARCHITECTURE","?"))
    print("Python",sys.version.split()[0])
    for name in ("git","java","javac","android","sdkmanager","agy","codex","uv","duckctl","rustc","cargo","ollama","llama-server"):
        print(name, "im Suchpfad" if shutil.which(name) else "nicht im Suchpfad")
    adb = find_adb()
    print("adb", "gefunden" if adb else "nicht gefunden")
    print("Fund bedeutet weder Funktionsnachweis noch bestätigte Hardwareunterstützung.")
    if not options.adb:
        return 0
    if not adb:
        return 2
    try:
        p = subprocess.run([adb,"devices"],stdin=subprocess.DEVNULL, capture_output=True,
                           encoding="utf-8", errors="replace", timeout=15, check=False)
    except (OSError,subprocess.TimeoutExpired):
        print("ADB-Aufruf fehlgeschlagen oder Zeitlimit erreicht.")
        return 3
    if p.returncode:
        print("ADB meldet Fehler.",p.returncode)
        return 3
    states = adb_states(p.stdout)
    print("ADB-Transporte ohne Kennungen",states or "keine")
    if states=={"device":1}:
        print("Genau ein bereiter Transport. Pixel-Identität vor Installation lokal prüfen.")
        return 0
    print("Zielgerät noch nicht eindeutig bereit. Keine Installation ausgeführt.")
    return 4

if __name__=="__main__":
    sys.exit(main())
