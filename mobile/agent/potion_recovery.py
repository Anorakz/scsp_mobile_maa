"""Recover stamina from verified potion inventory."""

import re
import time
from dataclasses import dataclass

import flows
from game_ui import await_state, locate, verified_click, wait_for
from screen_text import find_text, normalized, read_integer


RECOVERY_CLOSE = ("jp_recovery_close.png", 0.94, [565, 592, 157, 66])
CANCEL_ITEMS = ("jp_recovery_cancel.png", 0.94, [409, 595, 205, 60])
METER = (570, 477, 183, 35)
RECOVERY_CONFIRM = ("jp_recovery_confirm.png", 0.94, [551, 43, 244, 43])
CONFIRM_METER = (678, 165, 151, 35)
RECOVERY_RECEIPT = ("jp_recovery_receipt.png", 0.94, [586, 177, 143, 46])
RECEIPT_CLOSE = ("jp_recovery_receipt_close.png", 0.95, [563, 457, 155, 68])
RECEIPT_METER = (678, 340, 151, 33)
LB_TITLE = ("jp_lb_title.png", 0.94, [575, 43, 130, 43])
LB_INSUFFICIENT = ("jp_lb_insufficient.png", 0.94, [575, 170, 137, 52])
LB_INSUFFICIENT_CANCEL = ("jp_lb_insufficient_cancel.png", 0.94, [393, 448, 227, 87])
LB_INSUFFICIENT_RECOVER = ("jp_lb_insufficient_recover.png", 0.94, [651, 448, 234, 87])
LB_ITEMS_TAB = ("jp_lb_items_tab.png", 0.94, [730, 217, 238, 36])
LB_CHOOSE = ("jp_lb_choose.png", 0.94, [302, 482, 310, 55])
LB_ITEMS_TITLE = ("jp_lb_items_title.png", 0.94, [502, 42, 276, 43])
LB_POTION = ("jp_lb_potion.png", 0.95, [269, 113, 210, 102])
LB_PLUS = ("jp_lb_potion_plus.png", 0.94, [867, 168, 49, 48])
LB_QTY_ONE = ("jp_lb_potion_one.png", 0.97, [777, 173, 68, 37])
LB_USE = ("jp_lb_use.png", 0.94, [703, 603, 130, 52])
ST_TITLE = ("jp_st_title.png", 0.94, [574, 40, 138, 49])
ST_ITEMS_TAB = ("jp_st_items_tab.png", 0.94, [730, 217, 238, 36])
ST_CHOOSE = ("jp_st_choose.png", 0.94, [305, 480, 305, 57])
ST_ITEMS_TITLE = ("jp_st_items_title.png", 0.94, [504, 42, 270, 44])
ST_POTION = ("jp_st_potion.png", 0.95, [269, 108, 230, 101])
ST_PLUS = ("jp_st_plus.png", 0.94, [866, 161, 52, 51])
ST_QTY_ONE = ("jp_st_qty_one.png", 0.95, [773, 164, 75, 44])
ST_USE = ("jp_st_use.png", 0.94, [701, 601, 139, 56])


@dataclass(frozen=True)
class Recovery:
    label: str
    page: tuple
    items_tab: tuple
    choose: tuple
    item_page: tuple
    potion: tuple
    increment: tuple
    one: tuple
    use: tuple
    cap: int
    single_value: int


LB_RECOVERY = Recovery("LB 回復薬1", LB_TITLE, LB_ITEMS_TAB, LB_CHOOSE,
                       LB_ITEMS_TITLE, LB_POTION, LB_PLUS, LB_QTY_ONE, LB_USE, 20, 1)
ST_RECOVERY = Recovery("ST 回復薬10", ST_TITLE, ST_ITEMS_TAB, ST_CHOOSE,
                       ST_ITEMS_TITLE, ST_POTION, ST_PLUS, ST_QTY_ONE, ST_USE, 100, 10)


def is_recovery_screen(session, frame):
    return any(locate(session, frame, spec) for spec in (
        LB_INSUFFICIENT, LB_TITLE, LB_ITEMS_TITLE, ST_TITLE, ST_ITEMS_TITLE, RECOVERY_CONFIRM, RECOVERY_RECEIPT,
    ))


def dismiss_recovery(session, frame):
    for page, button in (
        (RECOVERY_RECEIPT, RECEIPT_CLOSE), (RECOVERY_CONFIRM, CANCEL_ITEMS),
        (LB_ITEMS_TITLE, CANCEL_ITEMS), (ST_ITEMS_TITLE, CANCEL_ITEMS),
        (LB_INSUFFICIENT, LB_INSUFFICIENT_CANCEL),
        (LB_TITLE, RECOVERY_CLOSE), (ST_TITLE, RECOVERY_CLOSE),
    ):
        if locate(session, frame, page):
            return verified_click(session, button, [page], item_recovery=True)
    return False


def recover_one_potion(session, recovery, return_to):
    # The blue item tab is a prerequisite. This flow never presses a currency tab.
    if not verified_click(session, recovery.choose, [recovery.page, recovery.items_tab], item_recovery=True):
        return False
    if not await_state(session, [recovery.item_page], 5):
        return False
    potion_page = [recovery.item_page, recovery.potion]
    if not verified_click(session, recovery.increment, potion_page, item_recovery=True):
        return False
    if not verified_click(session, recovery.use, [*potion_page, recovery.one], item_recovery=True):
        return False
    if not finish_recovery(session, recovery, return_to, recovery.single_value, 1000):
        return False
    flows.log(f"已提交 1 瓶 {recovery.label} 并回到任务界面")
    return True


def close_recovery(session, recovery, return_to):
    deadline = time.monotonic() + 8
    closed = False
    while time.monotonic() < deadline and session.alive():
        frame = session.capture()
        if locate(session, frame, recovery.page):
            if not closed:
                closed = verified_click(
                    session, RECOVERY_CLOSE, [recovery.page, recovery.items_tab], item_recovery=True,
                )
        elif not locate(session, frame, recovery.item_page) and locate(session, frame, return_to):
            return True
        time.sleep(0.6)
    return False


POTION_NAMES = {
    20: {1: "lb1", 3: "lb3"},
    100: {10: "st10", 25: "st25", 100: "st100"},
}


def greedy_potions(current, target, stock):
    remaining = max(0, target - current)
    quantities = {}
    for value in sorted(stock, reverse=True):
        count = min(stock[value], remaining // value)
        if count:
            quantities[value] = count
            remaining -= count * value
    return quantities


def item_meter(session, frame, recovery, expected_delta=0, *, roi=METER):
    readings = set()
    for result in find_text(session, frame, roi, single_line=False, threshold=0.75):
        match = re.fullmatch(r"([0-9:›>/▶]{2,9})/([0-9]{1,3})", normalized(result.text))
        if not match or int(match[2]) != recovery.cap:
            continue
        pair = match[1]
        # The small triangle can be omitted by OCR. Accept a split only if the planned increase uniquely verifies it.
        candidates = (
            [(pair[:split], pair[split:]) for split in range(1, len(pair))]
            if pair.isascii() and pair.isdigit()
            else [re.split(r"[:›>/▶]", pair)]
        )
        for parts in candidates:
            if len(parts) == 2 and all(re.fullmatch(r"0|[1-9][0-9]{0,3}", part) for part in parts):
                current, projected = map(int, parts)
                if projected <= 1000 and projected - current == expected_delta:
                    readings.add((current, projected))
    return next(iter(readings)) if len(readings) == 1 else None


def confirm_potions(session, recovery, amount, target):
    def read_confirmation(frame):
        if not locate(session, frame, RECOVERY_CONFIRM):
            return None
        meter = item_meter(session, frame, recovery, amount, roi=CONFIRM_METER)
        button = locate(session, frame, recovery.use)
        if meter and meter[1] <= target and button:
            return button, meter
        return None

    confirmation = wait_for(session, read_confirmation, timeout=6)
    if confirmation is None:
        flows.log("药剂补给 · 未能核对最终确认页的恢复数量", "WARN")
        return None
    button, meter = confirmation
    if not session.post_click(*button, item_recovery=True).wait().succeeded:
        return None
    return meter


def finish_recovery(session, recovery, return_to, amount, target):
    expected = confirm_potions(session, recovery, amount, target)
    if expected is None:
        return False

    def read_receipt(frame):
        if locate(session, frame, RECOVERY_RECEIPT):
            return item_meter(session, frame, recovery, amount, roi=RECEIPT_METER)
        return None

    receipt = wait_for(session, read_receipt, timeout=8)
    if receipt != expected or not verified_click(session, RECEIPT_CLOSE, [RECOVERY_RECEIPT], item_recovery=True):
        flows.log("药剂补给 · 未能核对恢复完成页", "WARN")
        return False
    flows.log(f"药剂补给 · 已核对恢复结果 {receipt[0]} → {receipt[1]}")
    return close_recovery(session, recovery, return_to)


def potion_row(session, frame, recovery, value):
    label = ("jp_recovery_" + POTION_NAMES[recovery.cap][value] + "_label.png", 0.93, [355, 98, 164, 330])
    center = locate(session, frame, label)
    return center[1] if center else None


def scroll_items(session, recovery, downward):
    if not locate(session, session.capture(), recovery.item_page):
        return False
    start, end = (387, 145) if downward else (151, 392)
    if not session.post_swipe(1006, start, 1006, end, item_recovery=True).wait().succeeded:
        return False
    time.sleep(0.55)
    return True


def scan_stock(session, recovery):
    stock = {}
    for page in range(2):
        frame = session.capture()
        if not locate(session, frame, recovery.item_page):
            return None
        for value in POTION_NAMES[recovery.cap]:
            y = potion_row(session, frame, recovery, value)
            if y is not None:
                owned = read_integer(session, frame, (817, y-16, 65, 32))
                if owned is None:
                    return None
                stock[value] = owned
        if len(stock) == len(POTION_NAMES[recovery.cap]) or page:
            return stock
        if not scroll_items(session, recovery, True):
            return None
    return stock


def select_potion_count(session, recovery, value, count):
    for downward in (None, True, False):
        if downward is not None and not scroll_items(session, recovery, downward):
            return False
        frame = session.capture()
        y = potion_row(session, frame, recovery, value)
        if y is not None and y + 82 < 436:
            break
    else:
        return False

    tens, singles = divmod(count, 10)
    for name, x, width, times in (("plus10", 929, 77, tens), ("plus1", 864, 54, singles)):
        for _ in range(times):
            frame = session.capture()
            row = potion_row(session, frame, recovery, value)
            if row is None or row + 82 >= 436:
                return False
            button = (f"jp_recovery_{name}.png", 0.90, [x, row + 27, width, 58])
            if not verified_click(session, button, [recovery.item_page], item_recovery=True):
                return False
            time.sleep(0.18)
    frame = session.capture()
    y = potion_row(session, frame, recovery, value)
    if y is None:
        return False
    return read_integer(session, frame, (780, y+34, 60, 43), threshold=0.65) == count


def refill_to_target(session, recovery, target, cost, open_button, return_to, *, allow_empty=False):
    if target == "full":
        target = recovery.cap
    if not cost <= target <= 1000:
        flows.log(f"补给上限 {target} 低于本轮消耗 {cost}", "WARN")
        return False
    if not verified_click(session, open_button, [return_to]) or not await_state(session, [recovery.page], 5):
        return False
    if not verified_click(session, recovery.choose, [recovery.page, recovery.items_tab], item_recovery=True):
        return False
    if not await_state(session, [recovery.item_page], 5):
        return False
    meter = item_meter(session, session.capture(), recovery)
    if meter is None or meter[0] != meter[1]:
        return False
    current = meter[0]
    stock = scan_stock(session, recovery) if current < target else {}
    if stock is None:
        return False
    plan = greedy_potions(current, target, stock)
    amount = sum(value * count for value, count in plan.items())
    if current + amount < cost and not allow_empty:
        flows.log(f"药剂补给 · 当前 {current}，上限 {target}，可补 {amount}，本轮需 {cost}", "WARN")
        if verified_click(session, CANCEL_ITEMS, [recovery.item_page], item_recovery=True):
            close_recovery(session, recovery, return_to)
        return False
    if not plan:
        if current >= target:
            flows.log(f"药剂补给 · 当前 {current}，已达到目标 {target}")
        else:
            flows.log(f"药剂补给 · 当前 {current}，没有可在目标 {target} 内使用的药剂")
        return (
            verified_click(session, CANCEL_ITEMS, [recovery.item_page], item_recovery=True)
            and close_recovery(session, recovery, return_to)
        )
    if any(not select_potion_count(session, recovery, value, count) for value, count in plan.items()):
        return False
    frame = session.capture()
    verified = item_meter(session, frame, recovery, amount)
    if verified is None or verified[1] > target or verified[1] - verified[0] != amount:
        return False
    button = locate(session, frame, recovery.use) if locate(session, frame, recovery.item_page) else None
    if not button or not session.post_click(*button, item_recovery=True).wait().succeeded:
        return False
    flows.log(f"药剂补给 · 预计 {verified[0]} → {verified[1]}，目标 {target}，瓶数 {plan}")
    return finish_recovery(session, recovery, return_to, amount, target)
