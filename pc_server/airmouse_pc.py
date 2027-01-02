#!/usr/bin/env python3
"""
مستقبل الفأرة الهوائية الصوتية على Windows
لا يحتاج أي مكتبات خارجية (Python القياسية فقط).
"""

import ctypes
import os
import secrets
import socket
import sys

UDP_PORT = 5055
IS_WINDOWS = sys.platform.startswith("win")

if IS_WINDOWS:
    user32 = ctypes.windll.user32
    MOUSEEVENTF_MOVE = 0x0001
    MOUSEEVENTF_LEFTDOWN = 0x0002
    MOUSEEVENTF_LEFTUP = 0x0004
    MOUSEEVENTF_RIGHTDOWN = 0x0008
    MOUSEEVENTF_RIGHTUP = 0x0010
    MOUSEEVENTF_WHEEL = 0x0800
    KEYEVENTF_KEYUP = 0x0002
    KEYEVENTF_UNICODE = 0x0004
    INPUT_KEYBOARD = 1

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", ctypes.c_ushort),
            ("wScan", ctypes.c_ushort),
            ("dwFlags", ctypes.c_ulong),
            ("time", ctypes.c_ulong),
            ("dwExtraInfo", ctypes.POINTER(ctypes.c_ulong)),
        ]

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [("dx", ctypes.c_long), ("dy", ctypes.c_long), ("mouseData", ctypes.c_ulong),
                    ("dwFlags", ctypes.c_ulong), ("time", ctypes.c_ulong),
                    ("dwExtraInfo", ctypes.POINTER(ctypes.c_ulong))]

    class INPUT_UNION(ctypes.Union):
        _fields_ = [("ki", KEYBDINPUT), ("mi", MOUSEINPUT)]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", ctypes.c_ulong), ("ii", INPUT_UNION)]

    def send_unicode_text(text: str):
        for ch in text:
            code = ord(ch)
            inp_down = INPUT(type=INPUT_KEYBOARD)
            inp_down.ii.ki = KEYBDINPUT(0, code, KEYEVENTF_UNICODE, 0, None)
            inp_up = INPUT(type=INPUT_KEYBOARD)
            inp_up.ii.ki = KEYBDINPUT(0, code, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP, 0, None)
            user32.SendInput(1, ctypes.byref(inp_down), ctypes.sizeof(INPUT))
            user32.SendInput(1, ctypes.byref(inp_up), ctypes.sizeof(INPUT))

    def move_mouse(dx: int, dy: int):
        if dx or dy:
            user32.mouse_event(MOUSEEVENTF_MOVE, int(dx), int(dy), 0, 0)

    def click(button: str):
        if button == "L":
            user32.mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, 0)
            user32.mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, 0)
        elif button == "R":
            user32.mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, 0)
            user32.mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, 0)
        elif button == "D":
            click("L")
            click("L")

    def scroll(amount: int):
        user32.mouse_event(MOUSEEVENTF_WHEEL, 0, 0, int(amount), 0)

    VK_MAP = {
        "enter": 0x0D,
        "back": 0x08,
        "space": 0x20,
        "esc": 0x1B,
        "up": 0x26,
        "down": 0x28,
        "left": 0x25,
        "right": 0x27,
        "pgup": 0x21,
        "pgdn": 0x22,
        "pgleft": 0x21,
        "pgright": 0x22,
        "volup": 0xAF,
        "voldown": 0xAE,
        "mute": 0xAD,
        "play": 0xB3,
    }

    def combo(*keys):
        for k in keys:
            user32.keybd_event(k, 0, 0, 0)
        for k in reversed(keys):
            user32.keybd_event(k, 0, KEYEVENTF_KEYUP, 0)

    def press_key(name: str):
        if name == "closewin":
            return combo(0x12, 0x73)  # Alt+F4
        if name == "save":
            return combo(0x11, 0x53)  # Ctrl+S
        if name == "browserback":
            return combo(0xA6)
        if name.lower() == "wind":  # Win + D shows the desktop
            for key, flags in ((0x5B, 0), (0x44, 0), (0x44, KEYEVENTF_KEYUP), (0x5B, KEYEVENTF_KEYUP)):
                user32.keybd_event(key, 0, flags, 0)
            return
        vk = VK_MAP.get(name.lower())
        if vk:
            user32.keybd_event(vk, 0, 0, 0)
            user32.keybd_event(vk, 0, KEYEVENTF_KEYUP, 0)
else:
    def send_unicode_text(text: str): print(f"[TYPE] {text}")
    def move_mouse(dx: int, dy: int): pass
    def click(button: str): print(f"[CLICK] {button}")
    def scroll(amount: int): print(f"[SCROLL] {amount}")
    def press_key(name: str): print(f"[KEY] {name}")


APPS = {"youtube": "https://youtube.com", "facebook": "https://facebook.com",
        "chrome": "chrome", "word": "winword"}


def open_app(name: str):
    target = APPS.get(name)  # قائمة محددة فقط
    if not target:
        return
    try:
        os.startfile(target)
    except (OSError, AttributeError):
        print("تعذّر فتح", name)


def load_pin() -> str:
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "pin.txt")
    if not os.path.exists(path):
        with open(path, "w") as f:
            f.write(str(1000 + secrets.randbelow(9000)))
    with open(path) as f:
        return f.read().strip()


def get_local_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def main():
    ip = get_local_ip()
    pin = load_pin()
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind(("0.0.0.0", UDP_PORT))
    print("=" * 52)
    print("  Voice AirMouse PC Receiver")
    print(f"  PC IP Address : {ip}")
    print(f"  UDP Port      : {UDP_PORT}")
    print(f"  Enter in the app: {ip}#{pin}")
    print("=" * 52)

    try:
        while True:
            raw, _addr = sock.recvfrom(4096)
            msg = raw.decode("utf-8", errors="ignore")
            got, sep, msg = msg.partition("|")
            if not sep or got != pin or not msg:
                continue
            parts = msg.split(",", 2)
            cmd = parts[0]
            try:
                if cmd == "M" and len(parts) == 3:
                    move_mouse(int(float(parts[1])), int(float(parts[2])))
                elif len(parts) < 2:
                    if cmd == "PING":
                        sock.sendto(b"PONG", _addr)
                elif cmd == "C":
                    click(parts[1])
                elif cmd == "S":
                    scroll(int(float(parts[1])))
                elif cmd == "K":
                    press_key(parts[1])
                elif cmd == "B":
                    for _ in range(min(int(parts[1]), 500)):
                        press_key("back")
                elif cmd == "O":
                    open_app(parts[1])
                elif cmd == "T":
                    send_unicode_text(msg[2:])
            except (ValueError, OverflowError, ctypes.ArgumentError):
                print("رسالة غير صالحة")
    except KeyboardInterrupt:
        print("\nStopped.")
    finally:
        sock.close()


if __name__ == "__main__":
    main()
