"""Exchange one daily-limited item using the Japanese client's in-game money."""

import time

import flows
from game_ui import locate, verified_click, wait_for
from platform_workflows import BACK
from reward_workflow import click_home, return_home as return_from_missions
from viewport import docked
from screen_text import read_text


HOME_ENTRY = ("jp_exchange_home.png", 0.87, [1209, 501, 54, 52])
EXCHANGE_PAGE = ("jp_exchange_page.png", 0.90, [16, 12, 154, 44])
MONEY_TAB = ("jp_exchange_money_tab.png", 0.80, [23, 103, 100, 50])
MONEY_TAB_OFF = ("jp_exchange_money_tab_off.png", 0.89, [23, 103, 100, 50])
FILTER_OFF = ("jp_exchange_filter_off.png", 0.89, [869, 625, 187, 51])
DAILY_ONE = ("jp_exchange_daily_one.png", 0.86, [471, 106, 737, 504])
PRICE_COIN = "jp_exchange_price_coin.png"
CONFIRM = ("jp_exchange_confirm.png", 0.90, [540, 41, 201, 44])
MONEY_CONFIRM = ("jp_exchange_money_confirm.png", 0.89, [552, 88, 176, 37])
NEEDED_COIN = ("jp_exchange_needed_coin.png", 0.91, [387, 379, 140, 35])
QUANTITY_ONE = ("jp_exchange_quantity_one.png", 0.89, [607, 300, 50, 38])
ONE_TO_ZERO = ("jp_exchange_one_to_zero.png", 0.90, [615, 477, 283, 41])
SUBMIT = ("jp_exchange_submit.png", 0.90, [696, 600, 143, 60])
CANCEL = ("jp_exchange_cancel.png", 0.94, [426, 600, 172, 60])
RECEIPT = ("jp_exchange_receipt.png", 0.89, [555, 102, 167, 47])
RECEIPT_COIN = ("jp_exchange_receipt_coin.png", 0.91, [388, 406, 149, 36])
RECEIPT_ONE = ("jp_exchange_receipt_one.png", 0.90, [865, 376, 36, 35])
RECEIPT_CLOSE = ("jp_exchange_receipt_close.png", 0.89, [550, 527, 180, 69])
BALANCE = (1090, 31, 164, 36)


def is_exchange_page(session, frame):
    return locate(session, frame, EXCHANGE_PAGE)


def is_exchange_receipt(session, frame):
    return locate(session, frame, RECEIPT)


def leave_exchange_screen(session, frame):
    for page, button in ((CONFIRM, CANCEL), (RECEIPT, RECEIPT_CLOSE), (EXCHANGE_PAGE, BACK)):
        if locate(session, frame, page):
            return verified_click(session, button, [page])
    return False


def is_money_page(session, frame):
    if not is_exchange_page(session, frame) or not locate(session, frame, MONEY_TAB):
        return False
    # Confirm the selected cyan tab independently of the resampled label.
    blue, green, red = docked(session, frame, "lt")[105:145, 130:190].mean(axis=(0, 1))
    return blue - red > 70 and green > 145


def money_amount(session, frame, roi):
    value = read_text(session, frame, roi).replace(",", "")
    return int(value) if value.isascii() and value.isdecimal() else None


def return_home(session, marker):
    return verified_click(session, BACK, [EXCHANGE_PAGE]) and return_from_missions(session, marker)


def daily_price_button(session, frame):
    if not is_money_page(session, frame) or not locate(session, frame, FILTER_OFF):
        return None
    limit = locate(session, frame, DAILY_ONE)
    if not limit:
        return None
    x, y = limit
    # The coin and the remaining-count label must belong to the same card.
    coin = locate(session, frame, (PRICE_COIN, 0.94, [x - 125, y + 35, 63, 53]))
    if coin:
        cx, cy = coin
        blue, green, red = frame[cy-8:cy+8, cx+24:cx+35].astype(int).mean(axis=(0, 1))
        if blue - red > 75 and green > 135:
            return coin
    return None


def finish_exchange(session, marker, expected=None):
    checks = (RECEIPT, RECEIPT_COIN, RECEIPT_ONE, ONE_TO_ZERO)

    def read_receipt(frame):
        if all(locate(session, frame, spec) for spec in checks):
            before = money_amount(session, frame, (574, 409, 140, 34))
            after = money_amount(session, frame, (771, 409, 138, 34))
            if before is not None and after is not None and after < before:
                return before, after
        return None

    amounts = wait_for(session, read_receipt)
    if amounts is None or (expected is not None and amounts != expected):
        return False, "EXCHANGE_RESULT_UNVERIFIED"
    before, after = amounts
    if not verified_click(session, RECEIPT_CLOSE, checks):
        return False, "EXCHANGE_RESULT_CLOSE_UNVERIFIED"
    if not wait_for(session, lambda frame: (
        is_money_page(session, frame) and money_amount(session, frame, BALANCE) == after
    )):
        return False, "EXCHANGE_BALANCE_UNVERIFIED"
    flows.log(f"交换所 · 已兑换 1 件，消耗 {before - after} 金币")
    return (True, "EXCHANGE_COMPLETE") if return_home(session, marker) else (False, "EXCHANGE_HOME_UNVERIFIED")


def run_exchange(session, marker):
    frame = session.capture()
    if is_exchange_receipt(session, frame):
        return finish_exchange(session, marker)
    if not is_exchange_page(session, frame):
        if not click_home(session, marker, HOME_ENTRY):
            return False, "EXCHANGE_ENTRY_UNVERIFIED"
        if not wait_for(session, lambda image: is_exchange_page(session, image)):
            return False, "EXCHANGE_ENTRY_UNVERIFIED"
    if not is_money_page(session, session.capture()):
        if not verified_click(session, MONEY_TAB_OFF, [EXCHANGE_PAGE]):
            return False, "EXCHANGE_MONEY_TAB_UNVERIFIED"
    if not wait_for(session, lambda image: (
        is_money_page(session, image) and locate(session, image, FILTER_OFF)
    )):
        return False, "EXCHANGE_LIST_UNVERIFIED"
    frame = session.capture()
    center = daily_price_button(session, frame)
    if center is None:
        # The daily offer is at the top. Return there if the player left the list scrolled down.
        if not session.post_swipe(825, 160, 825, 580).wait().succeeded:
            return False, "EXCHANGE_LIST_UNVERIFIED"
        time.sleep(0.7)
        if not wait_for(session, lambda image: is_money_page(session, image)):
            return False, "EXCHANGE_LIST_UNVERIFIED"
        frame = session.capture()
        center = daily_price_button(session, frame)
    if center is None:
        flows.log("交换所 · 未找到可用金币兑换的今日限兑一次物品")
        return bool(return_home(session, marker)), "EXCHANGE_NO_DAILY_ITEM"
    balance = money_amount(session, frame, BALANCE)
    if balance is None or not session.post_click(*center).wait().succeeded:
        return False, "EXCHANGE_ITEM_UNVERIFIED"

    def quoted_price(image):
        if all(locate(session, image, spec) for spec in (
            CONFIRM, MONEY_CONFIRM, NEEDED_COIN, QUANTITY_ONE, ONE_TO_ZERO,
        )):
            price = money_amount(session, image, (798, 379, 119, 34))
            if price is not None and 0 < price <= balance:
                return price
        return None

    price = wait_for(session, quoted_price, timeout=5)
    frame = session.capture() if price else None
    submit = locate(session, frame, SUBMIT)
    if not submit or quoted_price(frame) != price:
        verified_click(session, CANCEL, [CONFIRM])
        return False, "EXCHANGE_QUOTE_UNVERIFIED"
    if not session.post_click(*submit).wait().succeeded:
        return False, "EXCHANGE_SUBMIT_UNVERIFIED"

    return finish_exchange(session, marker, expected=(balance, balance - price))
