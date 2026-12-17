"""Android-specific recognition and resource checks for the Japanese client."""

import time
from dataclasses import replace

import flows
from viewport import docked
from game_ui import await_state, locate, read_balance, set_checkbox, verified_click, wait_for
from live_selection import (
    LB_TOPUP, LIVE_TEAM, SEARCH_BUTTONS, SONG_LIST, clear_song_filters, select_live_difficulty,
    select_live_unit, select_song, verify_team_song,
)
from popups import CONNECTION_ERROR
from potion_recovery import (
    LB_INSUFFICIENT, LB_INSUFFICIENT_RECOVER, LB_RECOVERY, LB_TITLE,
    dismiss_recovery, recover_one_potion, refill_to_target,
)
from screen_text import read_integer
from task_options import PlayOptions, RecoveryOption


MV_WATCH = ("jp_mv_watch.png", 0.83, [820, 630, 260, 90])
MV_UNIT = ("jp_mv_unit.png", 0.91, [9, 9, 240, 52])
MV_START = ("jp_mv_start.png", 0.89, [1040, 635, 235, 76])
MV_2D = ("jp_mv_2d.png", 0.90, [881, 434, 140, 50])
SONG_TOP = ("jp_song_list_top.png", 0.86, [212, 548, 75, 77])
PLAY_SKIP = ("jp_play_skip.png", 0.88, [560, 636, 524, 49])
PLAY_CONFIRM = ("jp_play_confirm.png", 0.93, [12, 9, 270, 52])
PLAY_START = ("jp_play_start.png", 0.90, [690, 638, 140, 69])
PLAY_CANCEL = ("jp_play_cancel.png", 0.94, [417, 635, 218, 72])
PLAY_RESULT = ("jp_play_result.png", 0.90, [470, 10, 344, 58])
PLAY_OK = ("jp_play_ok.png", 0.94, [573, 639, 135, 62])
PLAY_SONG = ("play_decide_button.png", 0.75, [1030, 630, 250, 90])
PLAY_LB_ONE = ("jp_play_lb_one.png", 0.92, [1156, 259, 87, 78])
PLAY_MAX_ON = ("jp_play_max_on.png", 0.97, [463, 368, 37, 39])
PLAY_MAX_OFF = ("jp_play_max_off.png", 0.97, [463, 368, 37, 39])
SONG_LIST_LB = (1106, 14, 58, 34)
BACK = ("mv_back_button.png", 0.78, [0, 630, 110, 90])
HOME_LIVE = ("jp_home_live_label.png", 0.84, [1100, 658, 153, 57])
EVENT_LIVE = ("jp_event_live_entry.png", 0.90, [1096, 644, 174, 63])
EVENT_MEDAL = ("jp_event_medal_gacha.png", 0.90, [915, 649, 171, 63])
STORY_PAGE = ("jp_story_page_title.png", 0.94, [10, 10, 151, 54])
REGULAR_LIVE_RESULTS = (
    ("jp_regular_live_clear.png", 0.90, [12, 12, 374, 52]),
    ("jp_regular_live_failed.png", 0.90, [12, 12, 390, 52]),
)
REGULAR_LIVE_SKIP = ("jp_regular_live_skip.png", 0.94, [1165, 12, 102, 53])
EVENT_RESULT = ("jp_live_event_result.png", 0.90, [12, 12, 450, 73])
EVENT_RESULT_OK = ("jp_live_event_result_ok.png", 0.94, [1100, 630, 125, 76])


def step_template(step, spec):
    name, score, roi = spec
    return dict(step, template=[name], threshold=[score], roi=[roi])


def run_steps(cfg, session, marker, mode, steps, *, wait=0, extra=()):
    flowcfg = cfg["flow"][mode]
    params = dict(
        flowcfg.get("confirm_params", {}),
        **{name: {"threshold": [score], "roi": [roi]} for name, score, roi in extra},
    )
    return flows._run_flow_generic(
        cfg, ctrl=session, tasker=session, hwnd=None, marker_hit_fn=marker, monitor=session,
        flowcfg=dict(flowcfg, steps=steps, confirm_params=params, start_delay_sec=wait),
        label={"mv": "MV 自动观看", "play": "跳过打歌"}[mode], short=mode, tag_prefix=mode,
    )


def is_mv_song_selection(session, frame):
    return bool(locate(session, frame, MV_WATCH) and locate(session, frame, PLAY_SONG))


def mv_watch_available(session, frame):
    if not is_mv_song_selection(session, frame):
        return False
    blue, green, red = docked(session, frame, "rb")[654:679, 832:851].mean(axis=(0, 1))
    return green > 135 and red > 150 and red - blue > 75


def choose_mv_song(session):
    if wait_for(session, lambda frame: mv_watch_available(session, frame), timeout=2):
        return True
    if locate(session, session.capture(), SEARCH_BUTTONS[1]):
        if not clear_song_filters(session):
            return False
        flows.log("MV · 筛选后的曲目无法观看，已重置筛选")
    if not verified_click(session, SONG_TOP, [SONG_LIST]):
        return False
    for attempt in range(5):
        if wait_for(session, lambda frame: mv_watch_available(session, frame), timeout=2):
            return True
        if attempt == 4 or not is_play_song_selection(session, session.capture()):
            return False
        if not session.post_click(522, 534).wait().succeeded:
            return False
    return False


def is_play_song_selection(session, frame):
    return bool(locate(session, frame, SONG_LIST))


def event_live_button(session, frame):
    return locate(session, frame, EVENT_LIVE) if locate(session, frame, EVENT_MEDAL) else None


def close_live_result(session, frame):
    controls = ((page, REGULAR_LIVE_SKIP) for page in REGULAR_LIVE_RESULTS)
    for page, button in (*controls, (PLAY_RESULT, PLAY_OK), (EVENT_RESULT, EVENT_RESULT_OK)):
        if locate(session, frame, page):
            return verified_click(session, button, [page])
    return False


def enter_song_list(session, marker):
    # The home Live button can lead to the event hub or directly to the list.
    def next_page(frame):
        if is_play_song_selection(session, frame):
            return "songs", None
        if button := event_live_button(session, frame):
            return "event", button
        if marker(frame) and (button := locate(session, frame, HOME_LIVE)):
            return "home", button
        return None

    previous = None
    for _ in range(3):
        def changed_page(frame):
            page = next_page(frame)
            return page if page and page[0] != previous else None

        state = wait_for(session, changed_page, timeout=18)
        if state is None:
            return False
        page, button = state
        if page == "songs":
            return True
        if not session.post_click(*button).wait().succeeded:
            return False
        flows.log(f"Live 入口 · 已点击{'活动页 Live' if page == 'event' else '主界面 Live'}")
        previous = page
    return False


def return_from_live_list(session, marker, *, from_setup=False):
    def page_kind(frame):
        if marker(frame):
            return "home"
        if from_setup and locate(session, frame, PLAY_CONFIRM):
            return "confirmation"
        if from_setup and locate(session, frame, LIVE_TEAM):
            return "team"
        if is_play_song_selection(session, frame) or is_mv_song_selection(session, frame):
            return "songs"
        if event_live_button(session, frame):
            return "event"
        return None

    previous = None
    retry_at = 0.0
    for _ in range(7 if from_setup else 5):
        def changed_page(frame):
            page = page_kind(frame)
            return page if page != previous or (page == "songs" and time.monotonic() >= retry_at) else None

        state = wait_for(session, changed_page, timeout=12)
        if state == "home":
            return True
        controls = {
            "confirmation": (PLAY_CANCEL, [PLAY_CONFIRM]),
            "team": (BACK, [LIVE_TEAM]),
            "songs": (BACK, [SONG_LIST]),
            "event": (BACK, [EVENT_MEDAL, EVENT_LIVE]),
        }
        if state not in controls:
            break
        button, prerequisites = controls[state]
        if state == "songs":
            def back_button(frame):
                if is_play_song_selection(session, frame) or is_mv_song_selection(session, frame):
                    return locate(session, frame, BACK)
                return None
            center = wait_for(session, back_button, timeout=5)
            if not center or not session.post_click(*center).wait().succeeded:
                break
            flows.log("Live · 已核对选曲页并点击返回")
            retry_at = time.monotonic() + 2.5
        elif not wait_for(session, lambda _: verified_click(session, button, prerequisites), timeout=5):
            break
        previous = state
    return False


def cancel_play_confirmation(session, frame):
    return bool(locate(session, frame, PLAY_CONFIRM) and verified_click(session, PLAY_CANCEL, [PLAY_CONFIRM]))


def return_from_mv(session, marker):
    if return_from_live_list(session, marker):
        return True, "MV_COMPLETE"
    if locate(session, session.capture(), CONNECTION_ERROR):
        return False, "MV_RETURN_RELOGIN"
    return False, "MV_HOME_UNVERIFIED"


def skip_mv(session, marker, controls, finish):
    fast_forward = (finish["template"][0], finish["threshold"][0], finish["roi"][0])
    started = time.monotonic()
    reveal_at = started
    clicked_at = None
    reveals = 0
    while session.alive() and time.monotonic() - started < 55:
        frame = session.capture()
        now = time.monotonic()
        if frame is None:
            time.sleep(0.15)
            continue
        if locate(session, frame, CONNECTION_ERROR):
            return False, "MV_RETURN_RELOGIN"
        if button := locate(session, frame, fast_forward):
            if clicked_at is None or now - clicked_at >= 2:
                if not session.post_click(*button).wait().succeeded:
                    return False, "MV_SKIP_CLICK_FAILED"
                clicked_at = now
                flows.log(f"MV · 识别到快进键并点击，启动后 {now-started:.2f}s，唤出控件 {reveals} 次")
        elif is_play_song_selection(session, frame) or is_mv_song_selection(session, frame):
            if clicked_at is not None:
                flows.log(f"MV · 快进后 {now-clicked_at:.2f}s 返回选曲")
                return return_from_mv(session, marker)
            if now - started > 12:
                return False, "MV_DID_NOT_START"
        elif clicked_at is not None:
            if marker(frame):
                return True, "MV_COMPLETE"
            if now - clicked_at > 24:
                return False, "MV_RETURN_UNVERIFIED"
        elif locate(session, frame, MV_UNIT):
            if now - started > 12:
                return False, "MV_DID_NOT_START"
        elif now >= reveal_at:
            if marker(frame) or locate(session, frame, LIVE_TEAM) or locate(session, frame, PLAY_CONFIRM):
                return False, "MV_PLAYBACK_UNVERIFIED"
            if not session.post_click(*controls["coord"]).wait().succeeded:
                return False, "MV_CONTROLS_UNVERIFIED"
            reveals += 1
            reveal_at = time.monotonic() + 1.2
        time.sleep(0.16)
    return False, "MV_RETURN_UNVERIFIED" if clicked_at else "MV_SKIP_NOT_FOUND"


def run_mv(cfg, session, marker):
    _, _, _, controls, finish, _ = cfg["flow"]["mv"]["steps"]
    frame = session.capture()
    requires_start = bool(locate(session, frame, MV_UNIT))
    if not requires_start:
        if not is_play_song_selection(session, frame) and not enter_song_list(session, marker):
            return False, "MV_ENTRY_UNVERIFIED"
        if not choose_mv_song(session):
            return False, "MV_NO_PLAYABLE_SONG"
        requires_start = not locate(session, session.capture(), MV_2D)
        if not verified_click(session, MV_WATCH, [SONG_LIST]):
            return False, "MV_WATCH_UNVERIFIED"
    if requires_start:
        if not wait_for(session, lambda _: verified_click(session, MV_START, [MV_UNIT]), timeout=18):
            return False, "MV_START_UNVERIFIED"
    flows.log("MV · 已启动，开始检测快进键")
    return skip_mv(session, marker, controls, finish)


def play_cost(session, frame, max_cost):
    checkbox = PLAY_MAX_ON if max_cost else PLAY_MAX_OFF
    if not locate(session, frame, PLAY_CONFIRM) or not locate(session, frame, checkbox):
        return None
    if not max_cost:
        return 1 if locate(session, frame, PLAY_LB_ONE) else None
    amount = read_integer(session, frame, (1157, 264, 72, 69))
    return amount if amount is not None and 1 <= amount <= 1000 else None


def prepare_lb_cost(session, max_cost):
    desired = (PLAY_MAX_ON, PLAY_MAX_OFF) if max_cost else (PLAY_MAX_OFF, PLAY_MAX_ON)
    if not set_checkbox(session, PLAY_CONFIRM, *desired):
        return None
    if not max_cost and not play_cost(session, session.capture(), False):
        # First notch of the LB slider, then reduce the number of rounds to one.
        if not session.post_click(87, 313).wait().succeeded:
            return None
        frame = session.capture()
        if not play_cost(session, frame, False) and locate(session, frame, PLAY_CONFIRM) and locate(session, frame, PLAY_MAX_OFF):
            if not session.post_click(632, 297).wait().succeeded:
                return None
    return wait_for(session, lambda frame: play_cost(session, frame, max_cost), timeout=4)


def finish_play(session, marker):
    deadline = time.monotonic() + 55
    left_team = False
    result_attempts = 0
    while time.monotonic() < deadline and session.alive():
        frame = session.capture()
        if result_attempts and frame is not None and marker(frame):
            flows.log("跳过打歌 · 已确认结算并返回主界面")
            return True, "PLAY_COMPLETE"
        for page, button in [(PLAY_RESULT, PLAY_OK), (EVENT_RESULT, EVENT_RESULT_OK)]:
            if locate(session, frame, page):
                if result_attempts >= 4 or not verified_click(session, button, [page]):
                    break
                result_attempts += 1
                time.sleep(2)
                break
        else:
            if result_attempts:
                if is_play_song_selection(session, frame) or event_live_button(session, frame):
                    if return_from_live_list(session, marker):
                        return True, "PLAY_COMPLETE"
                    return False, "PLAY_RETURN_UNVERIFIED"
                if not left_team and locate(session, frame, PLAY_SKIP):
                    left_team = verified_click(session, BACK, [PLAY_SKIP])
        time.sleep(0.8)
    return False, "PLAY_SETTLEMENT_UNVERIFIED"


def run_play(cfg, session, marker, options=PlayOptions()):
    for index in range(options.rounds):
        if not session.alive():
            return False, "CANCELLED"
        if index == 1:
            options = replace(options, recovery=RecoveryOption("off"))
        flows.log(f"跳过打歌 · 第 {index + 1}/{options.rounds} 轮")
        ok, reason = play_round(cfg, session, marker, options)
        if not ok or reason != "PLAY_COMPLETE":
            return ok, reason
    return True, "PLAY_COMPLETE"


def play_round(cfg, session, marker, options):
    _, decide, skip, *_ = cfg["flow"]["play"]["steps"]
    decide = dict(decide, confirm=PLAY_SKIP[0])
    skip = dict(step_template(skip, PLAY_SKIP), confirm=PLAY_CONFIRM[0])
    if not enter_song_list(session, marker):
        return False, "PLAY_ENTRY_UNVERIFIED"
    if options.recovery.target == "off" and read_balance(session, SONG_LIST, SONG_LIST_LB, LB_RECOVERY.cap, timeout=3) == 0:
        flows.log("跳过打歌 · 已确认剩余 0 LB，本轮跳过")
        if not return_from_live_list(session, marker):
            return False, "PLAY_RETURN_UNVERIFIED"
        return True, "PLAY_SKIPPED_LB_EMPTY"
    if not select_song(session, options.song):
        return False, "PLAY_SONG_UNVERIFIED"
    if not select_live_difficulty(session, PLAY_SONG):
        return False, "PLAY_DIFFICULTY_UNVERIFIED"
    ok, reason = run_steps(cfg, session, marker, "play", [decide], extra=[PLAY_SKIP])
    if not ok:
        return ok, reason
    if not verify_team_song(session, options.song):
        return False, "PLAY_SONG_UNVERIFIED"
    if options.song:
        flows.log(f"跳过打歌 · 已确认曲目 {options.song}")
    if not select_live_unit(session, options.unit):
        return False, "PLAY_UNIT_UNVERIFIED"
    if options.unit:
        flows.log(f"跳过打歌 · 已确认编队 {options.unit:02}")
    if options.recovery.top_up and not refill_to_target(
        session, LB_RECOVERY, options.recovery.top_up, 1, LB_TOPUP, LIVE_TEAM,
    ):
        return False, "LB_TOPUP_UNVERIFIED"
    ok, reason = run_steps(cfg, session, marker, "play", [skip], extra=[PLAY_CONFIRM])
    if not ok:
        return ok, reason

    for attempt in range(2):
        cost = prepare_lb_cost(session, options.max_cost)
        start = wait_for(session, lambda frame: locate(session, frame, PLAY_START)
                         if play_cost(session, frame, options.max_cost) == cost else None, timeout=6) if cost else None
        if not start:
            return False, "LB_COST_UNVERIFIED"
        if not session.post_click(*start).wait().succeeded:
            return False, "LB_COST_UNVERIFIED"
        flows.log(f"跳过打歌 · 已核对本轮消耗 {cost} LB")
        state = await_state(session, [PLAY_RESULT, EVENT_RESULT, LB_INSUFFICIENT, LB_TITLE], 22)
        if state in (PLAY_RESULT, EVENT_RESULT):
            return finish_play(session, marker)
        if state in (LB_INSUFFICIENT, LB_TITLE) and (attempt or not options.recovery.fallback):
            if not dismiss_recovery(session, session.capture()) or not await_state(session, [PLAY_CONFIRM], 8):
                return False, "LB_RECOVERY_DIALOG_UNVERIFIED"
            if not return_from_live_list(session, marker, from_setup=True):
                return False, "PLAY_RETURN_UNVERIFIED"
            flows.log("跳过打歌 · LB 不足，已返回主界面")
            return True, "PLAY_SKIPPED_LB_INSUFFICIENT"
        if state == LB_INSUFFICIENT:
            if not verified_click(session, LB_INSUFFICIENT_RECOVER, [LB_INSUFFICIENT], item_recovery=True):
                return False, "LB_RECOVERY_DIALOG_UNVERIFIED"
            state = await_state(session, [LB_TITLE], 8)
        if state != LB_TITLE:
            return False, "LB_RECOVERY_UNVERIFIED"
        if not recover_one_potion(session, LB_RECOVERY, PLAY_CONFIRM):
            return False, "LB_RECOVERY_UNVERIFIED"
    return False, "LB_RECOVERY_LIMIT"
