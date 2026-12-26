"""Run Japanese auto-produce rounds until the remaining ST is verified."""

import time

import flows
from game_ui import await_state, locate, read_balance, set_checkbox, verified_click, wait_for
from platform_workflows import BACK
from popups import CONNECTION_ERROR
from potion_recovery import ST_RECOVERY, dismiss_recovery, refill_to_target
from produce_selection import select_episode, select_group, select_produce_unit
from viewport import docked
from screen_text import read_integer, read_text
from task_options import GROUPS, ProduceOptions


MENU = ("jp_prod_menu.png", 0.89, [1205, 6, 62, 64])
MENU_PAGE = ("jp_main_menu_title.png", 0.89, [12, 11, 265, 47])
MENU_CLOSE = ("jp_main_menu_close.png", 0.90, [1197, 9, 67, 68])
MENU_CARD = ("jp_prod_card.png", 0.84, [319, 100, 276, 96])
# Event cards change the height and background of the top Produce tile.
# Keep the search above all other cards and require HUB on the same frame before tapping.
ENTRY = ("jp_prod_entry.png", 0.80, [735, 244, 246, 120])
HUB = ("jp_prod_hub_title.png", 0.90, [15, 12, 185, 41])
HUB_TOPUP = ("jp_prod_hub_topup.png", 0.91, [1158, 16, 40, 38])
HUB_ST = (1066, 15, 88, 24)
RECOVERY_ST = (737, 115, 106, 31)
MIN_ST = 10
EPISODE = ("jp_prod_episode.png", 0.93, [15, 13, 223, 47])
EPISODE_ST10 = ("jp_prod_st10.png", 0.91, [674, 628, 94, 55])
HARD = ("jp_prod_hard.png", 0.90, [687, 451, 90, 77])
HARD_LOCKED = ("jp_prod_hard_locked.png", 0.92, [690, 443, 85, 82])
HARD_OK = ("jp_prod_difficulty_ok.png", 0.92, [673, 560, 186, 56])
IDOL = ("jp_prod_idol.png", 0.94, [15, 13, 307, 47])
HARD_SELECTED = ("jp_prod_hard_on.png", 0.94, [429, 16, 112, 37])
IDOL_OK = ("jp_prod_idol_ok.png", 0.91, [1050, 625, 185, 56])
SUPPORT = ("jp_prod_support.png", 0.94, [13, 12, 275, 46])
SUPPORT_ROW = ("jp_prod_support_row.png", 0.96, [287, 172, 205, 382])
SUPPORT_CONFIRM = ("jp_prod_support_confirm.png", 0.94, [469, 37, 340, 53])
SUPPORT_OK = ("jp_prod_support_ok.png", 0.93, [679, 586, 177, 77])
FINAL = ("jp_prod_final.png", 0.93, [13, 12, 150, 46])
INHERIT_OPEN = (
    ("jp_prod_empty_inherit_light.png", 0.91, [970, 183, 87, 78]),
    ("jp_prod_empty_inherit.png", 0.91, [970, 183, 87, 78]),
    ("jp_prod_empty_inherit_current.png", 0.94, [970, 183, 87, 78]),
)
INHERIT = ("jp_prod_inherit.png", 0.94, [488, 41, 310, 50])
INHERIT_CANCEL = ("jp_recovery_cancel.png", 0.92, [395, 586, 233, 77])
INHERIT_BADGE = "jp_prod_inherit_remaining.png"
INHERIT_OK = ("jp_prod_inherit_ok.png", 0.93, [679, 586, 177, 77])
INHERITED = ("jp_prod_inherited.png", 0.93, [872, 298, 167, 46])
AUTO_ON = ("jp_prod_auto_on.png", 0.94, [1034, 575, 110, 42])
START = ("jp_prod_start.png", 0.91, [1040, 629, 199, 42])
ST_AMOUNT10 = ("jp_prod_st_amount10.png", 0.94, [1169, 665, 43, 32])
COST = ("jp_prod_cost.png", 0.86, [884, 625, 133, 78])
COST_DIALOG = ("jp_prod_cost_dialog.png", 0.94, [557, 106, 167, 47])
COST_MAX_ON = ("jp_prod_cost_max_on.png", 0.94, [704, 216, 54, 53])
COST_MAX_OFF = ("jp_prod_cost_max_off.png", 0.89, [704, 216, 54, 53])
COST_OK = ("jp_prod_cost_ok.png", 0.93, [684, 519, 174, 74])
COST_CANCEL = ("jp_prod_cost_cancel.png", 0.94, [411, 525, 190, 70])
SEASON = ("jp_prod_season.png", 0.94, [568, 41, 150, 48])
NEXT = ("jp_prod_next.png", 0.89, [535, 585, 210, 78])
AUDITION = ("jp_prod_audition_title.png", 0.90, [725, 48, 303, 54])
AUDITION_FAILURE = ("jp_prod_audition_failure.png", 0.88, [23, 579, 510, 128])
AUDITION_NEXT = ("jp_prod_audition_next.png", 0.91, [1093, 633, 137, 70])
FINISH = ("jp_prod_finish_header.png", 0.88, [0, 10, 279, 44])
FINISH_NEXT = ("jp_prod_finish_next.png", 0.92, [1100, 630, 123, 72])
RESULT = ("jp_prod_result_title.png", 0.90, [505, 39, 276, 53])
OBTAIN = ("jp_prod_obtain.png", 0.93, [1069, 585, 157, 63])
DONE = ("jp_prod_done.png", 0.86, [857, 630, 144, 72])
DONE_TITLE = ("jp_prod_done_title.png", 0.91, [7, 8, 247, 45])
MEMORIAL = ("jp_prod_memorial.png", 0.93, [1056, 637, 207, 63])
MEMORIAL_SKIP = ("jp_prod_memorial_skip.png", 0.94, [543, 174, 194, 51])
MEMORIAL_SKIP_TEXT = ("jp_prod_memorial_skip_text.png", 0.94, [524, 307, 231, 55])
MEMORIAL_YES = ("jp_prod_memorial_yes.png", 0.94, [704, 457, 128, 64])


class SetupConnectionError(Exception):
    """The game reported a connection error before spending ST."""


def wait_setup(session, page, timeout=55):
    state = await_state(session, [CONNECTION_ERROR, page], timeout)
    if state == CONNECTION_ERROR:
        raise SetupConnectionError
    return state == page


def progress_button(session, frame):
    for button, screen in (
        (DONE, DONE_TITLE), (MEMORIAL, DONE_TITLE), (OBTAIN, RESULT), (FINISH_NEXT, FINISH), (NEXT, SEASON),
    ):
        if locate(session, frame, screen) and locate(session, frame, button):
            return button, screen
    if locate(session, frame, AUDITION) and locate(session, frame, AUDITION_FAILURE):
        for button in (FINISH_NEXT, AUDITION_NEXT):
            if locate(session, frame, button):
                return button, AUDITION
    return None


def wait_click(session, button, prerequisites=(), *, timeout=20, offset=(0, 0)):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline and session.alive():
        if verified_click(session, button, prerequisites, offset=offset):
            flows.log(f"育成 · {button[0]} 已点击")
            return True
        if locate(session, session.capture(), CONNECTION_ERROR):
            raise SetupConnectionError
        time.sleep(0.6)
    return False


def produce_cost(session, frame):
    if locate(session, frame, FINAL) and locate(session, frame, AUTO_ON):
        if locate(session, frame, ST_AMOUNT10):
            return 10
        amount = read_integer(session, docked(session, frame, "rb"), (1166, 665, 53, 30))
        if amount in (20, 30, 40, 50):
            return amount
    return None


def configure_st_cost(session, max_cost):
    if not wait_click(session, COST, [FINAL, AUTO_ON]) or not await_state(session, [COST_DIALOG], 5):
        return None
    desired = (COST_MAX_ON, COST_MAX_OFF) if max_cost else (COST_MAX_OFF, COST_MAX_ON)
    if not set_checkbox(session, COST_DIALOG, *desired):
        return None
    if not max_cost and not session.post_click(442, 300).wait().succeeded:
        return None

    def read_multiplier(frame):
        if locate(session, frame, COST_DIALOG) and locate(session, frame, desired[0]):
            value = read_text(session, frame, (599, 220, 57, 37))
            if value in ("x1", "x2", "x3", "x4", "x5") and (max_cost or value == "x1"):
                return int(value[1])
        return None

    multiplier = wait_for(session, read_multiplier, timeout=4)
    if not multiplier or not verified_click(session, COST_OK, [COST_DIALOG, desired[0]]):
        return None
    cost = 10 * multiplier
    if wait_for(session, lambda frame: produce_cost(session, frame) == cost):
        return cost
    return None


def start_produce(session, max_cost):
    cost = configure_st_cost(session, max_cost)
    frame = session.capture() if cost else None
    start = locate(session, frame, START)
    if not start or produce_cost(session, frame) != cost:
        return False, "ST_COST_UNVERIFIED"
    if not session.post_click(*start).wait().succeeded:
        return False, "ST_COST_UNVERIFIED"
    flows.log(f"育成 · 已核对本轮消耗 {cost} ST")
    state = await_state(session, [SEASON, ST_RECOVERY.page], 50)
    if state == SEASON:
        return True, ""
    if state == ST_RECOVERY.page and dismiss_recovery(session, session.capture()):
        return False, "ST_CHANGED_BEFORE_START"
    return False, "PRODUCE_START_UNVERIFIED"


def finish_memorial(session):
    if not verified_click(session, MEMORIAL, [DONE_TITLE]):
        return False
    if not await_state(session, [MEMORIAL_SKIP, EPISODE], 8):
        # Entered the Memorial Live immediately after the verified settlement button.
        # A tap in the video asks for a separate skip confirmation.
        for _ in range(3):
            frame = session.capture()
            if locate(session, frame, EPISODE):
                return True
            if locate(session, frame, MEMORIAL_SKIP):
                break
            if frame is not None and not locate(session, frame, DONE_TITLE):
                loading, _ = flows.detect_loading_frame(frame, template="loading_now.png")
                if not loading:
                    session.post_click(640, 345).wait()
                    if await_state(session, [MEMORIAL_SKIP], 3):
                        break
            time.sleep(2)
    if locate(session, session.capture(), EPISODE):
        return True
    if not verified_click(session, MEMORIAL_YES, [MEMORIAL_SKIP, MEMORIAL_SKIP_TEXT]):
        return False
    return bool(await_state(session, [EPISODE, ENTRY], 20))


def finish_produce(session, marker, *, max_clicks, timeout):
    deadline = time.monotonic() + timeout
    previous_panel = None
    clicks = 0
    while time.monotonic() < deadline and session.alive():
        frame = session.capture()
        stage = progress_button(session, frame)
        if stage and stage[0] != NEXT:
            break
        if stage:
            panel = frame[100:541, 620:1243]
            changed = previous_panel is None or flows.frame_diff_score(previous_panel, panel) >= 2.5
            ready = frame[611:622, 548:568, 0].mean() >= 155
            if ready and changed:
                if clicks >= max_clicks or not verified_click(session, NEXT, [SEASON]):
                    return False, "PRODUCE_NEXT_LIMIT_OR_FAILED"
                clicks += 1
                previous_panel = panel.copy()
                flows.log(f"育成 · 第 {clicks} 段已推进")
                time.sleep(3)
        time.sleep(1)
    else:
        return False, "PRODUCE_SEASON_TIMEOUT"

    deadline = time.monotonic() + 65
    left_episode = False
    attempts = {}
    while time.monotonic() < deadline and session.alive():
        frame = session.capture()
        stage_completed = any(key in attempts for key in (DONE[0], MEMORIAL[0], AUDITION[0]))
        if stage_completed and frame is not None and marker(frame):
            flows.save_probe_frame(frame, "produce_return_home")
            if AUDITION[0] in attempts:
                flows.log("育成 · 试镜未通过，本轮结算已返回主界面")
            return True, "PRODUCE_COMPLETE"
        if stage_completed and locate(session, frame, HUB) and locate(session, frame, ENTRY):
            flows.save_probe_frame(frame, "produce_return_hub")
            return True, "PRODUCE_COMPLETE"
        stage = progress_button(session, frame)
        if stage and stage[0] != NEXT:
            button, screen = stage
            if button == MEMORIAL:
                if not finish_memorial(session):
                    return False, "PRODUCE_MEMORIAL_UNVERIFIED"
                attempts[MEMORIAL[0]] = 1
                deadline = time.monotonic() + 35
            else:
                checks = [screen, AUDITION_FAILURE] if screen == AUDITION else [screen]
                key = screen[0] if screen == AUDITION else button[0]
                if attempts.get(key, 0) < 4 and verified_click(session, button, checks):
                    attempts[key] = attempts.get(key, 0) + 1
                    flows.log(f"育成 · {key} 已推进")
                    time.sleep(2)
        elif stage_completed and not left_episode and locate(session, frame, EPISODE):
            left_episode = verified_click(session, BACK, [EPISODE])
        time.sleep(0.8)
    return False, "PRODUCE_HOME_UNVERIFIED"


def complete_round(cfg, session, marker):
    settings = cfg["flow"]["produce"]
    return finish_produce(session, marker, max_clicks=settings["max_next_clicks"], timeout=settings["next_loop_timeout_sec"])


def checked_st(session):
    current = read_balance(session, HUB, HUB_ST, ST_RECOVERY.cap)
    if current is not None:
        return current
    # The hub reading already requires two matching values and the exact capacity.
    # Use the recovery window only if the hub number could not be verified.
    if not verified_click(session, HUB_TOPUP, [HUB, ENTRY]):
        return None
    current = read_balance(session, ST_RECOVERY.page, RECOVERY_ST, ST_RECOVERY.cap)
    if not dismiss_recovery(session, session.capture()) or not await_state(session, [HUB], 8):
        return None
    return current


def open_hub(session):
    for _ in range(3):
        frame = session.capture()
        if locate(session, frame, HUB) and locate(session, frame, ENTRY):
            return True
        if not locate(session, frame, MENU_PAGE):
            if not wait_click(session, MENU, timeout=5) or not await_state(session, [MENU_PAGE], 7):
                continue
        if wait_click(session, MENU_CARD, [MENU_PAGE], timeout=6) and await_state(session, [HUB], 15):
            return True
    return False


def leave_setup(session, marker):
    for page in (FINAL, SUPPORT, IDOL, EPISODE, HUB):
        if locate(session, session.capture(), page):
            if not verified_click(session, BACK, [page]):
                return False
            time.sleep(1)
    return bool(wait_for(session, marker, timeout=12))


def available_inherit_card(session, frame):
    if not locate(session, frame, INHERIT):
        return None
    for row in (279, 449):
        for column in (29, 335, 641, 948):
            badge = locate(session, frame, (INHERIT_BADGE, 0.90, [column, row, 260, 53]))
            if badge:
                x, y = badge
                remaining = read_integer(session, frame, (x + 52, y - 10, 26, 22))
                if remaining is not None and 1 <= remaining <= 9:
                    return x, y - 60
    return None


def run_round(cfg, session, marker, options):
    if not wait_click(session, ENTRY, [HUB]):
        return False, "PRODUCE_SETUP_UNVERIFIED"
    if not wait_setup(session, EPISODE) or not select_group(session, options.group, EPISODE):
        return False, "PRODUCE_GROUP_UNVERIFIED"
    opened, reason = select_episode(session, options.episode, EPISODE, EPISODE_ST10)
    if not opened or not wait_setup(session, HARD_OK):
        return False, reason or "PRODUCE_EPISODE_UNVERIFIED"
    flows.log(f"育成 · 已确认 {GROUPS[options.group]} 第 {options.episode} 章")
    hard_locked = bool(locate(session, session.capture(), HARD_LOCKED))
    difficulty = HARD_LOCKED if hard_locked else HARD
    if hard_locked:
        flows.log("育成 · HARD 未解锁，沿用游戏已解锁的默认难度")
    elif not wait_click(session, HARD, [HARD_OK]):
        return False, "PRODUCE_DIFFICULTY_UNVERIFIED"
    if not wait_click(session, HARD_OK, [difficulty]) or not wait_setup(session, IDOL):
        return False, "PRODUCE_DIFFICULTY_UNVERIFIED"
    if not select_produce_unit(session, options.unit, IDOL):
        return False, "PRODUCE_UNIT_UNVERIFIED"
    if options.unit:
        flows.log(f"育成 · 已确认第 {options.unit} 号编队")
    setup = [
        (IDOL_OK, [IDOL] if hard_locked else [IDOL, HARD_SELECTED]),
        (SUPPORT_ROW, [SUPPORT]), (SUPPORT_OK, [SUPPORT_CONFIRM]),
    ]
    for button, checks in setup:
        if not wait_click(session, button, checks):
            return False, f"PRODUCE_SETUP_UNVERIFIED: {button[0]}"
    if not wait_setup(session, FINAL):
        return False, "PRODUCE_FINAL_UNVERIFIED"
    empty = wait_for(session, lambda frame: next(
        (button for button in INHERIT_OPEN if locate(session, frame, button)), None,
    ) if locate(session, frame, FINAL) else None, timeout=4)
    if empty:
        if not verified_click(session, empty, [FINAL]):
            return False, "PRODUCE_INHERIT_ENTRY_UNVERIFIED"
        card = wait_for(session, lambda frame: available_inherit_card(session, frame), timeout=12)
        if card is None or not session.post_click(*card).wait().succeeded:
            return False, "PRODUCE_INHERIT_UNAVAILABLE"
        if not wait_click(session, INHERIT_OK, [INHERIT]) or not wait_setup(session, FINAL):
            return False, "PRODUCE_INHERIT_UNCONFIRMED"
    frame = session.capture()
    if not locate(session, frame, INHERITED) or any(locate(session, frame, button) for button in INHERIT_OPEN):
        return False, "PRODUCE_INHERIT_UNCONFIRMED"
    started, reason = start_produce(session, options.max_cost)
    if not started:
        return False, reason
    return complete_round(cfg, session, marker)


def run_produce(cfg, session, marker, options=ProduceOptions(), *, resume=False, reconnect=None):
    completed = 0
    if resume:
        ok, reason = complete_round(cfg, session, marker)
        if not ok:
            return ok, reason
        completed = 1
    target = options.recovery.top_up
    fallback = options.recovery.fallback
    recheck = False
    connection_retries = 0
    while session.alive():
        try:
            if not open_hub(session):
                return False, "PRODUCE_HUB_UNVERIFIED"
            available = checked_st(session)
            if available is None:
                return False, "ST_BALANCE_UNVERIFIED"
            flows._LAST_PRODUCE_ST_READING = str(available)
            flows.log(f"育成 · 已结算 {completed} 轮，已核对剩余 {available} ST")
            if target or fallback and available < MIN_ST:
                limit = target or available + MIN_ST
                target = 0
                fallback = False
                if not refill_to_target(
                    session, ST_RECOVERY, limit, MIN_ST, HUB_TOPUP, HUB, allow_empty=True,
                ):
                    return False, "ST_TOPUP_UNVERIFIED"
                continue
            if available < MIN_ST:
                if not leave_setup(session, marker):
                    return False, "PRODUCE_HOME_UNVERIFIED"
                flows._LAST_PRODUCE_STOP_REASON = "st_below_10"
                flows._LAST_PRODUCE_DIAG["rounds"] = completed
                return True, "PRODUCE_ST_BELOW_10"
            ok, reason = run_round(cfg, session, marker, options)
        except SetupConnectionError:
            ok, reason = False, "PRODUCE_SETUP_CONNECTION"
        if ok:
            completed += 1
            recheck = False
            connection_retries = 0
        elif reason == "ST_CHANGED_BEFORE_START" and not recheck and leave_setup(session, marker):
            recheck = True
        elif reason == "PRODUCE_SETUP_CONNECTION" and connection_retries < 2 and reconnect and reconnect():
            connection_retries += 1
        else:
            return False, reason
    return False, "CANCELLED"
