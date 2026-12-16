"""Song search and saved Live unit selection."""

import time

import flows
from game_ui import cycle_number, locate, verified_click, wait_for
from screen_text import find_text, normalized, read_integer


SONG_LIST = ("jp_song_select_title.png", 0.92, [12, 10, 169, 45])
ALL_SONGS = ("jp_song_all.png", 0.86, [60, 58, 97, 88])
DECIDE_LOCKED = ("jp_song_decide_locked.png", 0.92, [1044, 636, 50, 54])
MASTER_LOCK = ("jp_song_master_lock.png", 0.93, [1188, 524, 43, 51])
EASY_BUTTON = ("jp_song_easy.png", 0.92, [837, 506, 83, 85])
DIFFICULTIES = (
    ("MASTER", 1208),
    ("EXPERT", 1126),
    ("HARD", 1043),
    ("NORMAL", 960),
    ("EASY", 878),
)
SEARCH_BUTTONS = (
    ("jp_song_search_button.png", 0.89, [287, 638, 70, 66]),
    ("jp_song_search_button_on.png", 0.89, [287, 638, 70, 66]),
)
SEARCH_TITLE = ("jp_song_search_title.png", 0.94, [560, 38, 161, 51])
SEARCH_KEY = ("jp_song_search_key.png", 0.93, [206, 147, 160, 46])
SEARCH_FILTER_TAB = ("jp_song_search_filter_tab.png", 0.91, [772, 102, 178, 40])
SEARCH_RESET = ("jp_song_search_reset.png", 0.90, [922, 517, 139, 56])
SEARCH_OK = ("jp_song_search_apply.png", 0.93, [703, 591, 131, 65])
SEARCH_CANCEL = ("jp_song_search_cancel.png", 0.94, [405, 591, 214, 70])
NATIVE_DONE_BUTTONS = (
    ("jp_song_native_done_wide.png", 0.94, [1148, 626, 131, 88]),
    ("jp_song_native_done.png", 0.94, [1148, 626, 131, 88]),
    # The foreground control covers the right end of this Android button.
    ("jp_song_native_done_zh_confirm.png", 0.93, [1152, 622, 61, 69]),
)
LIVE_TEAM = ("jp_play_team_title.png", 0.93, [12, 9, 210, 48])
TEAM_PREVIOUS = ("jp_play_team_previous.png", 0.87, [14, 371, 59, 88])
TEAM_NEXT = ("jp_play_team_next.png", 0.87, [1205, 371, 66, 88])
LB_TOPUP = ("jp_play_lb_topup.png", 0.91, [1157, 13, 52, 48])


def matches_song(text, expected):
    text = normalized(text).replace("…", "...")
    return text == expected or (
        text.endswith("...") and len(text) >= 11 and expected.startswith(text[:-3])
    )


def has_song(session, frame, song, roi):
    matches = [
        result for result in find_text(session, frame, roi, single_line=False)
        if matches_song(result.text, normalized(song))
    ]
    return matches[0] if len(matches) == 1 else None


def select_all_songs(session):
    for attempt in range(3):
        frame = session.capture()
        if not locate(session, frame, SONG_LIST):
            return False
        center = locate(session, frame, ALL_SONGS)
        if center:
            return session.post_click(*center).wait().succeeded
        if attempt == 2 or not session.post_swipe(106, 146, 106, 580).wait().succeeded:
            return False
        time.sleep(0.7)


def native_search_button(session, frame):
    if locate(session, frame, SEARCH_TITLE):
        return next((button for button in NATIVE_DONE_BUTTONS if locate(session, frame, button)), None)
    return None


def dismiss_search(session, frame):
    button = native_search_button(session, frame) or SEARCH_CANCEL
    return verified_click(session, button, [SEARCH_TITLE])


def open_keyword_search(session):
    def search_mode(frame):
        if locate(session, frame, SEARCH_TITLE):
            if locate(session, frame, SEARCH_KEY):
                return "keyword"
            if locate(session, frame, SEARCH_FILTER_TAB):
                return "sort"
        return None

    mode = wait_for(session, search_mode)
    if mode != "sort":
        return mode == "keyword"
    if not verified_click(session, SEARCH_FILTER_TAB, [SEARCH_TITLE]):
        return False
    if not wait_for(session, lambda frame: search_mode(frame) == "keyword"):
        return False
    flows.log("选曲 · 已从排序页切到关键词筛选")
    return True


def clear_song_filters(session):
    inactive, active = SEARCH_BUTTONS
    if not verified_click(session, active, [SONG_LIST]) or not open_keyword_search(session):
        return False
    if not verified_click(session, SEARCH_RESET, [SEARCH_TITLE, SEARCH_KEY]):
        return False
    if not verified_click(session, SEARCH_OK, [SEARCH_TITLE, SEARCH_KEY]):
        return False
    return bool(wait_for(session, lambda frame: locate(session, frame, SONG_LIST) and locate(session, frame, inactive)))


def select_song(session, song):
    if not song:
        return True
    if not select_all_songs(session):
        return False
    time.sleep(0.6)
    if not any(verified_click(session, button, [SONG_LIST]) for button in SEARCH_BUTTONS):
        return False
    if not open_keyword_search(session):
        return False
    keyword_roi = (219, 212, 835, 35)
    frame = session.capture()
    if not has_song(session, frame, song, keyword_roi):
        previous_length = sum(len(result.text) for result in find_text(session, frame, keyword_roi, single_line=False))
        if not session.post_click(453, 230).wait().succeeded:
            return False
        done = wait_for(session, lambda frame: native_search_button(session, frame))
        if not done:
            flows.log("选曲 · 未识别输入框的确认按钮", "WARN")
            return False
        if not session.replace_input_text(song, previous_length):
            flows.log("曲名输入失败。日文输入需要 MaaFwApp 的文字输入无障碍权限。", "WARN")
            return False
        if not verified_click(session, done, [SEARCH_TITLE]):
            return False
        if not wait_for(session, lambda frame: has_song(session, frame, song, keyword_roi)):
            return False
    if not verified_click(session, SEARCH_OK, [SEARCH_TITLE]):
        return False

    def find_result(frame):
        if locate(session, frame, SONG_LIST):
            return has_song(session, frame, song, (300, 86, 550, 550))
        return None

    result = wait_for(session, find_result, timeout=15)
    if result is None:
        return False
    x, y, width, height = result.box
    if not session.post_click(x + width // 2, y + height // 2).wait().succeeded:
        return False
    time.sleep(0.6)
    return True


def select_live_difficulty(session, decide):
    def selected(name, x):
        return (f"jp_song_{name.lower()}_selected.png", 0.91, [x - 37, 501, 74, 89])

    easy = selected(*DIFFICULTIES[-1])
    frame = session.capture()
    if not locate(session, frame, SONG_LIST) or not (
        locate(session, frame, EASY_BUTTON) or locate(session, frame, easy)
    ):
        return False
    for name, x in DIFFICULTIES:
        frame = session.capture()
        if not locate(session, frame, SONG_LIST):
            return False
        if name == "MASTER" and locate(session, frame, MASTER_LOCK):
            continue
        badge = selected(name, x)
        if not locate(session, frame, badge) and not session.post_click(x, 550).wait().succeeded:
            return False
        if wait_for(session, lambda image: (
            locate(session, image, SONG_LIST) and locate(session, image, badge)
            and locate(session, image, decide) and not locate(session, image, DECIDE_LOCKED)
        ), timeout=3):
            flows.log(f"跳过打歌 · 已确认最高可打难度 {name}")
            return True
    return False


def verify_team_song(session, song):
    if not song:
        return True
    return bool(wait_for(
        session, lambda frame: locate(session, frame, LIVE_TEAM) and has_song(session, frame, song, (107, 96, 613, 50)),
    ))


def select_live_unit(session, unit):
    def read_slot(frame):
        if locate(session, frame, LIVE_TEAM):
            return read_integer(session, frame, (73, 174, 46, 46))
        return None

    return cycle_number(session, unit, read_slot, TEAM_PREVIOUS, TEAM_NEXT, LIVE_TEAM)
