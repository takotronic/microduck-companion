"""LAN discovery (mDNS via optional zeroconf + fast threaded /24 TCP probe) & 3-Port diagnostics.

Discovers Pollen Robotics Microduck units on the local network:
  - TCP 9444: Wi-Fi RPC Lane (`duck-gateway` -> `btd::lane`)
  - TCP 9443: WebRTC Media Gateway (`duck-gateway` -> `mediad`)
  - TCP 9446: Optional Audio Bridge (`duck-audio-bridge`)
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor, as_completed
import ipaddress
import socket
import time
from typing import Any

try:
    from zeroconf import ServiceBrowser, ServiceListener, Zeroconf  # type: ignore

    ZEROCONF_AVAILABLE = True
except Exception:  # pragma: no cover - optional dependency
    ServiceBrowser = None  # type: ignore
    ServiceListener = object  # type: ignore
    Zeroconf = None  # type: ignore
    ZEROCONF_AVAILABLE = False

PORT_LANE_9444 = 9444
PORT_MEDIA_9443 = 9443
PORT_AUDIO_9446 = 9446
PORT_SSH_22 = 22


def _probe_tcp_port(ip: str, port: int, timeout: float = 0.28) -> tuple[bool, float]:
    t0 = time.perf_counter()
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        err = sock.connect_ex((ip, port))
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return (err == 0), ms
    except Exception:
        return False, round((time.perf_counter() - t0) * 1000.0, 1)
    finally:
        try:
            sock.close()
        except Exception:
            pass


def _detect_local_ipv4() -> str | None:
    """Determine the primary private LAN IPv4 address without sending any network packets."""
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect(("192.0.2.1", 80))
            ip = s.getsockname()[0]
            addr = ipaddress.ip_address(ip)
            if addr.is_private and not addr.is_loopback:
                return ip
        finally:
            s.close()
    except Exception:
        pass
    try:
        _, _, ips = socket.gethostbyname_ex(socket.gethostname())
        for ip in ips:
            addr = ipaddress.ip_address(ip)
            if addr.is_private and not addr.is_loopback:
                return ip
    except Exception:
        pass
    return None


def _browse_mdns(timeout_s: float = 1.4) -> dict[str, dict[str, Any]]:
    """Browse mDNS service records when `zeroconf` is installed."""
    found: dict[str, dict[str, Any]] = {}
    if not ZEROCONF_AVAILABLE:
        return found

    class _Listener(ServiceListener):
        def add_service(self, zc: Any, service_type: str, name: str) -> None:
            try:
                info = zc.get_service_info(service_type, name, timeout=800)
                if not info:
                    return
                low = f"{name} {info.server}".lower()
                if service_type == "_http._tcp.local." and not any(k in low for k in ("duck", "pollen", "microduck")):
                    return
                addrs = info.parsed_scoped_addresses() if hasattr(info, "parsed_scoped_addresses") else []
                for ip in addrs:
                    try:
                        if ipaddress.ip_address(ip).version != 4:
                            continue
                    except ValueError:
                        continue
                    label = name.split(".", 1)[0]
                    found[ip] = {
                        "ip": ip,
                        "name": label,
                        "hostname": (info.server or "").rstrip("."),
                        "source": "mdns",
                    }
            except Exception:
                return

        def update_service(self, zc: Any, service_type: str, name: str) -> None:
            self.add_service(zc, service_type, name)

        def remove_service(self, zc: Any, service_type: str, name: str) -> None:
            pass

    zc = None
    try:
        zc = Zeroconf()
        listener = _Listener()
        for svc in ("_microduck._tcp.local.", "_pollen._tcp.local.", "_http._tcp.local."):
            ServiceBrowser(zc, svc, listener)
        time.sleep(max(0.2, min(timeout_s, 3.0)))
    except Exception:
        pass
    finally:
        if zc is not None:
            try:
                zc.close()
            except Exception:
                pass
    return found


def discover_ducks(
    timeout_s: float = 2.0,
    probe_subnet: bool = True,
    subnet_cidr: str | None = None,
) -> dict[str, Any]:
    """Discover Microduck robots via mDNS (if zeroconf installed) + fast threaded /24 TCP 9444 scan."""
    t0 = time.perf_counter()
    candidates: dict[str, dict[str, Any]] = {}

    # 1. mDNS browse (optional zeroconf)
    if ZEROCONF_AVAILABLE:
        candidates.update(_browse_mdns(timeout_s=min(1.4, timeout_s)))

    # 2. Fast threaded /24 LAN probe on TCP 9444
    scanned_subnet = ""
    if probe_subnet:
        if subnet_cidr:
            net = ipaddress.ip_network(subnet_cidr, strict=False)
            local_ip = None
        else:
            local_ip = _detect_local_ipv4()
            net = ipaddress.ip_network(f"{local_ip}/24", strict=False) if local_ip else None
        if net is not None:
            scanned_subnet = str(net)
            hosts = [str(h) for h in net.hosts() if str(h) != local_ip]
            probe_timeout = min(0.25, max(0.08, timeout_s / 8.0))
            with ThreadPoolExecutor(max_workers=64) as pool:
                futs = {pool.submit(_probe_tcp_port, ip, PORT_LANE_9444, probe_timeout): ip for ip in hosts}
                for fut in as_completed(futs):
                    ip = futs[fut]
                    try:
                        is_open, ms = fut.result()
                    except Exception:
                        continue
                    if is_open:
                        entry = candidates.setdefault(
                            ip,
                            {"ip": ip, "name": f"duck-{ip.split('.')[-1]}", "hostname": "", "source": "lan_probe"},
                        )
                        entry["port_9444"] = True
                        entry["latency_ms"] = ms

    # 3. Enrich every discovered candidate with 9444 / 9443 / 9446 port status
    ducks: list[dict[str, Any]] = []
    for ip, info in sorted(candidates.items()):
        p9444_open, p9444_ms = _probe_tcp_port(ip, PORT_LANE_9444, 0.45)
        p9443_open, _ = _probe_tcp_port(ip, PORT_MEDIA_9443, 0.45)
        p9446_open, _ = _probe_tcp_port(ip, PORT_AUDIO_9446, 0.45)
        if not (p9444_open or p9443_open or p9446_open) and info.get("source") != "mdns":
            continue
        ducks.append(
            {
                "ip": ip,
                "name": info.get("name") or f"duck-{ip.split('.')[-1]}",
                "hostname": info.get("hostname", ""),
                "source": info.get("source", "lan_probe"),
                "latency_ms": info.get("latency_ms", p9444_ms),
                "ports": {
                    "9444": p9444_open,
                    "9443": p9443_open,
                    "9446": p9446_open,
                },
            }
        )

    elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 1)
    if ducks:
        msg = f"{len(ducks)} Microduck(s) im WLAN gefunden ({elapsed_ms} ms)."
    else:
        mdns_hint = "" if ZEROCONF_AVAILABLE else " (Hinweis: optionales Paket 'zeroconf' nicht installiert — nur /24-Scan genutzt.)"
        msg = f"Keine Microduck im lokalen Netz ({scanned_subnet or 'unbekannt'}) gefunden.{mdns_hint}"
    return {
        "ok": True,
        "zeroconf_available": ZEROCONF_AVAILABLE,
        "scanned_subnet": scanned_subnet,
        "elapsed_ms": elapsed_ms,
        "ducks": ducks,
        "message_de": msg,
    }


def diagnose_ports(
    ip: str,
    has_setup_code: bool = False,
    timeout: float = 1.2,
) -> dict[str, Any]:
    """Probe the 3 Microduck LAN ports (9444, 9443, 9446) + optional SSH (22) with plain-German hints."""
    clean_ip = (ip or "").strip()
    if not clean_ip:
        return {
            "ok": False,
            "ip": "",
            "ports": {},
            "hints_de": ["Bitte zuerst eine IP-Adresse eingeben oder die WLAN-Suche starten."],
            "summary_de": "Keine IP-Adresse angegeben.",
        }

    # Resolve hostname if needed (e.g. duck-ab12.local)
    resolved_ip = clean_ip
    try:
        resolved_ip = socket.gethostbyname(clean_ip)
    except Exception:
        return {
            "ok": False,
            "ip": clean_ip,
            "ports": {},
            "hints_de": [
                f"Hostname „{clean_ip}“ konnte im Netzwerk nicht aufgelöst werden. "
                "Prüfe die IP-Adresse oder ob die Ente im selben WLAN ist."
            ],
            "summary_de": "Host nicht auflösbar.",
        }

    port_defs = [
        (PORT_LANE_9444, "Steuerung (RPC-Lane)"),
        (PORT_MEDIA_9443, "Kamera (WebRTC-Gateway)"),
        (PORT_AUDIO_9446, "Audio-Bridge (Mikro/Lautsprecher)"),
        (PORT_SSH_22, "SSH-Wartung (nur für Installation)"),
    ]
    results: dict[str, dict[str, Any]] = {}
    for port, label in port_defs:
        is_open, ms = _probe_tcp_port(resolved_ip, port, timeout=timeout)
        results[str(port)] = {
            "port": port,
            "label": label,
            "open": is_open,
            "latency_ms": ms,
        }

    p9444 = results["9444"]["open"]
    p9443 = results["9443"]["open"]
    p9446 = results["9446"]["open"]
    p22 = results["22"]["open"]

    hints: list[str] = []
    if not p9444 and not p9443:
        hints.append(
            "Ente antwortet nicht auf Port 9444 oder 9443. Prüfe, ob die Microduck eingeschaltet ist, "
            "sich im selben WLAN wie dieser Windows-PC befindet und keine Firewall lokale Ports blockiert."
        )
        summary = "Ente im WLAN nicht erreichbar."
    else:
        if p9444 and not has_setup_code:
            hints.append(
                "Steuerungs-Port 9444 ist erreichbar! Scanne oder füge jetzt den QR-Setup-Code (md1:...) ein, "
                "damit Windows den verschlüsselten Noise-Tunnel öffnen kann."
            )
        if not p9444:
            hints.append("Port 9444 (Steuerung) ist geschlossen — duck-gateway auf der Ente prüfen.")
        if not p9443:
            hints.append("Port 9443 (Live-Kamera / mediad) ist geschlossen — Kameradienst auf der Ente prüfen.")
        if not p9446:
            hints.append(
                "Port 9446 (Audio-Bridge) ist noch nicht aktiv. Für direktes Enten-Mikrofon & Lautsprecher "
                "starte unten den 1-Klick SSH Audio-Bridge-Assistenten (reversibel im RAM, kein RootFS-Eingriff)."
            )
        if p22:
            hints.append("SSH-Port 22 ist offen — der 1-Klick Audio-Bridge-Assistent kann sofort verbinden.")

        if p9444 and p9443 and p9446 and has_setup_code:
            summary = "Alle 3 Ports (9444 Steuerung, 9443 Kamera, 9446 Audio) und Setup-Code sind bereit!"
        elif p9444 and p9443:
            summary = "Steuerung (9444) & Kamera (9443) erreichbar" + (" · Audio-Bridge (9446) optional." if not p9446 else " · Setup-Code fehlt noch.")
        else:
            summary = "Teilweise erreichbar — siehe Hinweise unten."

    return {
        "ok": True,
        "ip": clean_ip,
        "resolved_ip": resolved_ip,
        "has_setup_code": has_setup_code,
        "ports": results,
        "hints_de": hints,
        "summary_de": summary,
    }
