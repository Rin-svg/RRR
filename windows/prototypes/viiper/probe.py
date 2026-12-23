"""Prototype J0 : manette Xbox 360 virtuelle via l'API locale de VIIPER.

Usage : py -3 probe.py [duree_en_secondes]
"""

import json
import math
import socket
import struct
import sys
import time

HOST = "127.0.0.1"
PORT = 3242
DURATION_S = int(sys.argv[1]) if len(sys.argv) > 1 else 600

A = 0x1000
B = 0x2000
X = 0x4000
Y = 0x8000
DPAD_UP = 0x0001
DPAD_DOWN = 0x0002
DPAD_LEFT = 0x0004
DPAD_RIGHT = 0x0008
START = 0x0010
BACK = 0x0020
LEFT_THUMB = 0x0040
RIGHT_THUMB = 0x0080
LEFT_SHOULDER = 0x0100
RIGHT_SHOULDER = 0x0200
GUIDE = 0x0400


def api(req: str) -> str:
    with socket.create_connection((HOST, PORT), timeout=5) as s:
        s.sendall(req.encode("utf-8") + b"\0")
        chunks = []
        while True:
            data = s.recv(4096)
            if not data:
                break
            chunks.append(data)
    return b"".join(chunks).decode("utf-8")


def state(buttons=0, lt=0, rt=0, lx=0, ly=0, rx=0, ry=0) -> bytes:
    # 20 bytes, little-endian: uint32 buttons, uint8 LT, uint8 RT,
    # int16 LX, LY, RX, RY, 6 reserved bytes.
    return struct.pack("<IBBhhhh6x", buttons, lt, rt, lx, ly, rx, ry)


def clamp16(v: int) -> int:
    return max(-32768, min(32767, int(v)))


def send(stream: socket.socket, packet: bytes, steps: int, step_s: float = 0.05) -> None:
    for _ in range(steps):
        stream.sendall(packet)
        time.sleep(step_s)


print("ping:", api("ping"), flush=True)
bus_list = json.loads(api("bus/list"))["buses"]
bus_id = bus_list[0] if bus_list else json.loads(api("bus/create"))["busId"]
print("bus:", bus_id, flush=True)

bus_devices = json.loads(api(f"bus/{bus_id}/list")).get("devices", [])
xbox = next((d for d in bus_devices if d.get("type") == "xbox360"), None)
if xbox is not None:
    print("existing xbox360 device:", xbox, flush=True)
    dev_id = xbox["devId"]
else:
    dev = json.loads(api(f'bus/{bus_id}/add {{"type":"xbox360"}}'))
    print("device added:", dev, flush=True)
    dev_id = dev["devId"]

stream = socket.create_connection((HOST, PORT), timeout=5)
stream.sendall(f"bus/{bus_id}/{dev_id}".encode("utf-8") + b"\0")
print(f"stream open: bus/{bus_id}/{dev_id}", flush=True)

# Neutral state first so the device settles.
send(stream, state(), 20)
print("neutral sent; starting animation", flush=True)

end = time.time() + DURATION_S
cycle = 0
while time.time() < end:
    cycle += 1

    # Face buttons, one at a time (1.0 s each).
    for name, flag in (
        ("A", A), ("B", B), ("X", X), ("Y", Y),
        ("D-pad up", DPAD_UP), ("D-pad down", DPAD_DOWN),
        ("D-pad left", DPAD_LEFT), ("D-pad right", DPAD_RIGHT),
        ("Start", START), ("Back", BACK),
        ("LB", LEFT_THUMB), ("RB", RIGHT_THUMB),
        ("LT", 0), ("RT", 0),
    ):
        if time.time() >= end:
            break
        print(f"press {name}", flush=True)
        if name == "LT":
            send(stream, state(lt=255), 20)
            send(stream, state(), 10)
        elif name == "RT":
            send(stream, state(rt=255), 20)
            send(stream, state(), 10)
        else:
            send(stream, state(buttons=flag), 20)
            send(stream, state(), 10)

    # Left stick: one full turn (2.5 s), then center.
    if time.time() < end:
        print("left stick circle", flush=True)
        for i in range(50):
            a = 2 * math.pi * i / 50
            send(stream, state(lx=clamp16(math.sin(a) * 30000), ly=clamp16(-math.cos(a) * 30000)), 1)
        send(stream, state(), 10)

    # Right stick: left/right and up/down (2.0 s).
    if time.time() < end:
        print("right stick sweep", flush=True)
        for i in range(50):
            a = 2 * math.pi * i / 50
            send(stream, state(rx=clamp16(math.sin(a) * 30000), ry=clamp16(math.cos(a) * 30000)), 1)
        send(stream, state(), 10)

    # Triggers: ramp RT up and down (2.0 s).
    if time.time() < end:
        print("triggers ramp", flush=True)
        for i in range(0, 101):
            send(stream, state(rt=i * 255 // 100), 1)
        for i in range(100, -1, -1):
            send(stream, state(rt=i * 255 // 100), 1)
        send(stream, state(), 10)

stream.close()
print("done", flush=True)
