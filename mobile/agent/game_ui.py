"""Verified interactions shared by the Japanese game workflows."""

import re
import time

import flows
from viewport import ANCHOR, Viewport, docked
from screen_text import read_text


def locate(session, frame, spec):
    if frame is None:
        return None
    vp = getattr(session, "viewport", None)
    name, threshold, roi = spec
    dock = "lt" if name.startswith("jp_prod_group_") else ANCHOR.get(name)
    if dock and isinstance(vp, Viewport) and frame is vp.frame:
        ox, oy = vp.origin(dock)
        x, y, w, h = roi
        hit, center, _ = flows._mv_match(session, vp.image, name, threshold, [x+ox, y+oy, w, h])
        if hit:
            return center[0] - vp.cx, center[1] - vp.cy
        return None
    hit, center, _ = flows._mv_match(session, frame, *spec)
    return center if hit else None


def await_state(session, specs, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline and session.alive():
        frame = session.capture()
        for spec in specs:
            if locate(session, frame, spec):
                return spec
        time.sleep(0.6)
    return None


def wait_for(session, read, timeout=8):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline and session.alive():
        value = read(session.capture())
        if value:
            return value
        time.sleep(0.4)
    return None


def read_balance(session, page, roi, capacity, *, timeout=5):
    previous = None

    def confirm(frame):
        nonlocal previous
        field = docked(session, frame, "rt") if page[0] == "jp_prod_hub_title.png" else frame
        reading = read_text(session, field, roi, threshold=0.74) if locate(session, frame, page) else ""
        match = re.fullmatch(r"(0|[1-9][0-9]{0,3})/([0-9]+)", reading)
        current = int(match[1]) if match and int(match[2]) == capacity and int(match[1]) <= 1000 else None
        verified = (current,) if current is not None and current == previous else None
        previous = current
        return verified

    result = wait_for(session, confirm, timeout=timeout)
    return result[0] if result else None


def verified_click(session, spec, prerequisites=(), *, item_recovery=False, offset=(0, 0)):
    frame = session.capture()
    center = locate(session, frame, spec)
    if not center or any(not locate(session, frame, rule) for rule in prerequisites):
        return False
    x, y = center
    return session.post_click(x + offset[0], y + offset[1], item_recovery=item_recovery).wait().succeeded


def set_checkbox(session, page, desired, other):
    def matches(frame):
        return locate(session, frame, page) and locate(session, frame, desired)

    if matches(session.capture()):
        return True
    return bool(verified_click(session, other, [page]) and wait_for(session, matches, timeout=4))


def cycle_number(session, target, read_number, previous, following, page):
    if target == 0:
        return True
    current = wait_for(session, read_number)
    seen = set()
    while current is not None and current != target and current not in seen:
        seen.add(current)
        if not verified_click(session, following if target > current else previous, [page]):
            return False
        current = wait_for(session, lambda frame: different_number(read_number(frame), current), timeout=4)
    return current == target


def different_number(number, previous):
    return number if number != previous else None
