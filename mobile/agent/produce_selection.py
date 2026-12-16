"""Choose a produce group, one of its three episodes, and a saved unit."""

from viewport import docked, relative
from game_ui import cycle_number, locate, verified_click, wait_for
from screen_text import read_integer


EPISODE_PREVIOUS = ("jp_prod_episode_prev.png", 0.86, [540, 525, 70, 90])
EPISODE_NEXT = ("jp_prod_episode_next.png", 0.86, [833, 525, 68, 90])
EPISODE_LOCK = ("jp_prod_episode_lock.png", 0.93, [540, 535, 350, 65])
UNIT_PREVIOUS = ("jp_prod_unit_prev.png", 0.87, [12, 313, 62, 93])
# The upper end is tappable above the default floating control.
UNIT_NEXT = ("jp_prod_unit_next_visible.png", 0.90, [1209, 323, 29, 31])


def select_group(session, group, page):
    if group == "current":
        return True
    logo = (f"jp_prod_group_{group}.png", 0.72, [38, 53, 170, 601])
    selected_logo = ("jp_prod_group_noctchill_on.png", 0.90, logo[2]) if group == "noctchill" else None

    def find(frame):
        return locate(session, frame, logo) if locate(session, frame, page) else None

    def selected(frame):
        if selected_logo and locate(session, frame, page) and locate(session, frame, selected_logo):
            return True
        center = find(frame)
        if center is None:
            return False
        y = center[1] - relative(session, 0, 0, "lt")[1]
        row = docked(session, frame, "lt")[y-15:y+16, 198:207].astype(int)
        blue, green, red = row.transpose(2, 0, 1)
        return ((blue > 210) & (green > 160) & (green - red > 42)).mean() > 0.5

    frame = session.capture()
    if selected(frame):
        return True
    if not find(frame):
        if not locate(session, frame, page) or not session.post_swipe(*relative(session, 139, 169, "lt"), *relative(session, 139, 462, "lt")).wait().succeeded:
            return False
        if not wait_for(session, find):
            return False
    if not verified_click(session, logo, [page]):
        return False
    return bool(wait_for(session, selected))


def select_episode(session, episode, page, cost_badge):
    def episode_number(frame):
        if locate(session, frame, page):
            return read_integer(session, docked(session, frame, "cb"), (599, 580, 88, 62), threshold=0.70)
        return None

    if not cycle_number(session, episode, episode_number, EPISODE_PREVIOUS, EPISODE_NEXT, page):
        return False, "PRODUCE_EPISODE_NOT_FOUND"
    frame = session.capture()
    if locate(session, frame, EPISODE_LOCK):
        return False, "PRODUCE_EPISODE_LOCKED"
    if episode_number(frame) != episode or not verified_click(session, cost_badge, [page], offset=(0, -76)):
        return False, "PRODUCE_EPISODE_UNVERIFIED"
    return True, ""


def select_produce_unit(session, unit, page):
    def read_slot(frame):
        if not locate(session, frame, page):
            return None
        frame = docked(session, frame, "cb")
        active = []
        for number, x in enumerate((620, 640, 660), start=1):
            blue, green, red = frame[702:707, x-2:x+3].mean(axis=(0, 1))
            if blue > 222 and green - red > 55:
                active.append(number)
        return active[0] if len(active) == 1 else None

    return cycle_number(session, unit, read_slot, UNIT_PREVIOUS, UNIT_NEXT, page)
