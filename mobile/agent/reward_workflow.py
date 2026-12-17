"""Collect free rewards from the Japanese client's gift box and mission screens."""

import time

import flows
from game_ui import locate, verified_click, wait_for
from platform_workflows import BACK, STORY_PAGE
from viewport import docked, relative
from screen_text import find_text, normalized


GIFT_HOME = ("jp_claim_gift_home.png", 0.75, [1119, 498, 71, 67])
MISSION_HOME = ("jp_claim_mission_home.png", 0.85, [1037, 497, 74, 68])
GIFT = ("jp_claim_gift_title.png", 0.92, [506, 37, 269, 50])
GIFT_ALL = ("jp_claim_gift_all.png", 0.89, [789, 592, 214, 67])
GIFT_CLOSE = ("jp_claim_gift_close.png", 0.90, [308, 592, 153, 68])
GIFT_EMPTY = ("jp_claim_gift_empty.png", 0.90, [396, 273, 482, 61])
MISSION = ("jp_claim_mission_title.png", 0.90, [16, 10, 171, 48])
MISSION_ALL = ("jp_claim_mission_all.png", 0.89, [999, 608, 240, 74])
MISSION_ALL_OFF = ("jp_claim_mission_all_off.png", 0.89, [999, 608, 240, 74])
DAILY_METER = ("jp_claim_mission_daily_meter.png", 0.89, [332, 54, 125, 60])
EVENT_DATE = ("jp_claim_mission_event_date.png", 0.92, [536, 42, 134, 613])
EVENT_CLAIM_DEADLINE = ("jp_claim_mission_event_claim_deadline.png", 0.89, [536, 42, 134, 613])
EVENT_ARROW = "jp_claim_mission_event_arrow.png"


def nav_pair(name, roi, *, active=0.79, inactive=0.82):
    return (
        (f"jp_claim_mission_{name}_on.png", active, roi),
        (f"jp_claim_mission_{name}_off.png", inactive, roi),
    )


DAILY = nav_pair("daily", [15, 111, 213, 58], active=0.72)
SEASON = nav_pair("season", [15, 202, 213, 58], active=0.72)
SEASON_LABEL = ("jp_claim_mission_season_label.png", 0.80, [15, 202, 213, 58])
MAIN = nav_pair("main", [15, 294, 206, 65], active=0.72, inactive=0.75)
EVENT = nav_pair("event", [15, 385, 143, 159], active=0.72, inactive=0.73)
SEASON_TASKS = nav_pair("season_tasks", [480, 132, 145, 46], active=0.86)
SEASON_REWARDS = nav_pair("season_rewards", [945, 132, 113, 48], active=0.89)


def is_rewards_page(session, frame):
    return locate(session, frame, GIFT) or locate(session, frame, MISSION)


def return_home(session, marker):
    def page_kind(frame):
        if frame is None:
            return None
        if locate(session, frame, GIFT):
            return "gift"
        if locate(session, frame, MISSION):
            return "mission"
        if locate(session, frame, STORY_PAGE):
            return "story"
        return "home" if marker(frame) else None

    for _ in range(4):
        page = wait_for(session, page_kind)
        if page is None:
            return False
        if page == "home":
            return True
        if page == "gift":
            clicked = verified_click(session, GIFT_CLOSE, [GIFT])
        else:
            clicked = verified_click(session, BACK, [STORY_PAGE if page == "story" else MISSION])
        if not clicked:
            return False
        time.sleep(1.2)
    return False


def click_home(session, marker, button):
    def target(frame):
        return locate(session, frame, button) if marker(frame) else None

    center = wait_for(session, target)
    if not center:
        return False
    time.sleep(0.35)
    fresh = target(session.capture())
    return bool(fresh and abs(fresh[0]-center[0]) <= 3 and abs(fresh[1]-center[1]) <= 3
                and session.post_click(*fresh).wait().succeeded)


def is_blue(frame, center):
    x, y = center
    blue, green, red = frame[y-13:y+13, x-91:x-81].mean(axis=(0, 1))
    return blue - red > 65 and green > 135


def blue_button(session, frame, spec):
    center = locate(session, frame, spec)
    return center if center and is_blue(frame, center) else None


def selected_row(session, frame, y):
    row = docked(session, frame, "lt")[y-9:y+9]
    for stripe in (row[:, 255:266], row[:, 223:250]):
        blue, green, red = stripe.mean(axis=(0, 1))
        if blue - red > 70 and green > 145:
            return True
    return False


def open_tab(session, names, prerequisites=(MISSION,)):
    active, inactive = names

    def is_active(frame):
        selected = locate(session, frame, active)
        if not selected or not all(locate(session, frame, rule) for rule in prerequisites):
            return False
        if names in (DAILY, SEASON, MAIN, EVENT):
            # Text contrast varies with the background. Confirm the cyan row
            # away from the label and the notification badge.
            y = selected[1] - relative(session, 0, 0, "lt")[1]
            return selected_row(session, frame, y)
        return True

    for _ in range(3):
        if is_active(session.capture()):
            return True
        clicked = verified_click(session, inactive, prerequisites)
        if not clicked and names == SEASON:
            clicked = verified_click(session, SEASON_LABEL, prerequisites)
        if clicked and wait_for(session, is_active, timeout=2.5):
            return True
        time.sleep(0.7)
    return False


def claim_mission(session, name, anchor):
    def classify(frame):
        if not locate(session, frame, MISSION):
            return None
        if not (anchor(frame) if callable(anchor) else locate(session, frame, anchor)):
            return None
        center = blue_button(session, frame, MISSION_ALL)
        if center:
            return "claim", center
        disabled = locate(session, frame, MISSION_ALL_OFF)
        if disabled and not is_blue(frame, disabled):
            return "empty", None
        return None

    for attempt in range(5):
        state = wait_for(session, classify)
        if not state:
            return False
        if state[0] == "empty":
            status = "领取完成" if attempt else "无待领奖励"
            flows.log(f"领取奖励 · {name}{status}")
            return True
        if attempt == 4 or not session.post_click(*state[1]).wait().succeeded:
            return False
        time.sleep(1.4)
    return False


def collect_gifts(session, marker):
    recovered_story = False
    for _ in range(12):
        frame = session.capture()
        if frame is not None and not locate(session, frame, GIFT) and marker(frame):
            if not click_home(session, marker, GIFT_HOME):
                return False
            page = wait_for(session, lambda image: next(
                (spec for spec in (GIFT, STORY_PAGE) if locate(session, image, spec)), None
            ))
            if page == STORY_PAGE and not recovered_story:
                recovered_story = True
                if return_home(session, marker):
                    continue
            if page != GIFT:
                return False
            frame = session.capture()
        if not locate(session, frame, GIFT):
            return False
        button = blue_button(session, frame, GIFT_ALL)
        if button is None:
            return bool(locate(session, frame, GIFT_EMPTY) and return_home(session, marker))
        if not session.post_click(*button).wait().succeeded:
            return False
        time.sleep(1.0)
        if not wait_for(session, lambda image: image is not None and (locate(session, image, GIFT) or marker(image))):
            return False
        flows.log("领取奖励 · 已处理一批礼物")
    return False


def limited_badge(session, frame):
    if not locate(session, frame, MISSION):
        return False
    event = locate(session, frame, EVENT[1])
    if not event or event[1] - relative(session, 0, 0, "lt")[1] < 470:
        return False  # No extra row between main and events.
    badge = docked(session, frame, "lt")[409:431, 222:252]
    blue, green, red = badge.transpose(2, 0, 1)
    return ((red > 205) & (green < 105) & (blue < 165)).sum() >= 130


def collect_limited(session):
    if not limited_badge(session, session.capture()):
        return True
    if not limited_badge(session, session.capture()):
        return False
    if not session.post_click(*relative(session, 115, 418, "lt")).wait().succeeded:
        return False
    # Only the verified free bulk-claim button is allowed on an inserted tab.
    return claim_mission(session, "限时任务", lambda frame: selected_row(session, frame, 418))


def collect_events(session):
    if not open_tab(session, EVENT):
        return False
    frame = session.capture()
    dates = [
        result.box for result in find_text(session, frame, (537, 42, 132, 607), single_line=False)
        if normalized(result.text) in {"開催期間", "受取期限"}
    ]
    rows = [y + height // 2 for _, y, _, height in dates]
    if not rows:
        date = locate(session, frame, EVENT_DATE) or locate(session, frame, EVENT_CLAIM_DEADLINE)
        rows = [date[1]] if date else []
    for y in sorted(set(rows)):
        arrow = (EVENT_ARROW, 0.91, [1170, max(52, y - 67), 56, 66])
        if not verified_click(session, arrow, [MISSION, EVENT[0]]):
            return False
        if not claim_mission(session, "活动任务", EVENT[0]):
            return False
        if not verified_click(session, BACK, [MISSION, EVENT[0]]):
            return False
        if not wait_for(session, lambda frame: locate(session, frame, MISSION) and locate(session, frame, EVENT[0])):
            return False
        time.sleep(0.5)
    return True


def run_rewards(session, marker):
    if not return_home(session, marker) or not collect_gifts(session, marker):
        return False, "GIFT_COLLECTION_UNVERIFIED"
    if not click_home(session, marker, MISSION_HOME):
        return False, "MISSION_ENTRY_UNVERIFIED"
    if not wait_for(session, lambda frame: locate(session, frame, MISSION)):
        return False, "MISSION_ENTRY_UNVERIFIED"
    if not open_tab(session, DAILY) or not claim_mission(session, "每日任务", DAILY_METER):
        return False, "DAILY_MISSION_COLLECTION_UNVERIFIED"
    if not open_tab(session, SEASON) or not open_tab(session, SEASON_TASKS, (MISSION, SEASON[0])):
        return False, "SEASON_ENTRY_UNVERIFIED"
    if not claim_mission(session, "赛季任务", SEASON_TASKS[0]):
        return False, "SEASON_MISSION_COLLECTION_UNVERIFIED"
    if not open_tab(session, SEASON_REWARDS, (MISSION, SEASON[0])):
        return False, "SEASON_REWARDS_ENTRY_UNVERIFIED"
    if not claim_mission(session, "赛季奖励", SEASON_REWARDS[0]):
        return False, "SEASON_REWARDS_COLLECTION_UNVERIFIED"
    if not open_tab(session, MAIN) or not claim_mission(session, "主线任务", MAIN[0]):
        return False, "MAIN_MISSION_COLLECTION_UNVERIFIED"
    if not collect_limited(session):
        return False, "LIMITED_MISSION_COLLECTION_UNVERIFIED"
    if not collect_events(session):
        return False, "EVENT_MISSION_COLLECTION_UNVERIFIED"
    return (True, "REWARDS_COMPLETE") if return_home(session, marker) else (False, "REWARDS_HOME_UNVERIFIED")
