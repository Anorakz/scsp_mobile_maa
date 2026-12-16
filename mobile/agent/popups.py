"""Close known Japanese game overlays using their dismiss controls."""

import time

import flows
from game_ui import locate, verified_click


NOTICE = ("jp_popup_notice.png", 0.91, [255, 45, 243, 54])
NOTICE_CLOSE = ("jp_popup_notice_close.png", 0.94, [520, 582, 240, 90])
DAILY = ("jp_popup_daily_title.png", 0.91, [566, 41, 482, 141])
DAILY_REFRESH = ("jp_popup_daily_refresh.png", 0.87, [1013, 654, 253, 53])
EVENT_LIVE_HELP = ("jp_popup_event_live_help.png", 0.91, [331, 88, 617, 78])
EVENT_LIVE_HELP_CLOSE = ("jp_popup_event_live_help_close.png", 0.94, [523, 590, 235, 74])
REWARD = ("jp_prod_reward_title.png", 0.90, [544, 36, 192, 56])
GIFTS_RECEIVED = ("jp_popup_gift_received.png", 0.90, [544, 36, 192, 56])
REWARD_CLOSE = ("jp_prod_reward_close.png", 0.90, [559, 590, 162, 67])
LEVEL_UP = ("jp_prod_level_title.png", 0.91, [403, 15, 495, 123])
LEVEL_BONUS = ("jp_prod_level_bonus.png", 0.90, [533, 391, 215, 55])
LEVEL_NEXT = ("jp_play_level_next.png", 0.90, [462, 611, 360, 75])
VOCAL_UNLOCK = ("jp_popup_vocal_unlock.png", 0.94, [285, 5, 720, 89])
VOCAL_LATER = ("jp_popup_vocal_later.png", 0.96, [400, 612, 222, 80])
EXPIRY = ("jp_popup_item_expiry.png", 0.94, [501, 38, 278, 52])
EXPIRY_CLOSE = ("jp_popup_expiry_close.png", 0.94, [515, 582, 250, 90])
CONNECTION_ERROR = ("jp_popup_connection_error.png", 0.90, [390, 278, 500, 122])
RETURN_TO_TITLE = ("jp_popup_return_title.png", 0.92, [528, 451, 225, 83])


def recover_connection(session, frame):
    if not locate(session, frame, CONNECTION_ERROR):
        return False
    if not verified_click(session, RETURN_TO_TITLE, [CONNECTION_ERROR]):
        return False
    flows.log("通信错误 · 已返回标题，重新登录", "WARN")
    return True


def popup_action(session, frame):
    if locate(session, frame, NOTICE):
        return "活动公告", locate(session, frame, NOTICE_CLOSE)
    if locate(session, frame, EXPIRY):
        return "道具到期提醒", locate(session, frame, EXPIRY_CLOSE)
    if locate(session, frame, VOCAL_UNLOCK):
        return "歌唱分配解锁", locate(session, frame, VOCAL_LATER)
    if locate(session, frame, GIFTS_RECEIVED):
        return "礼物到账", locate(session, frame, REWARD_CLOSE)
    if locate(session, frame, REWARD):
        return "领取奖励", locate(session, frame, REWARD_CLOSE)
    if locate(session, frame, EVENT_LIVE_HELP):
        return "活动 Live 玩法说明", locate(session, frame, EVENT_LIVE_HELP_CLOSE)
    if locate(session, frame, DAILY) and locate(session, frame, DAILY_REFRESH):
        # This stamp card has no close button and advances on a tap within the card.
        return "每日签到", (830, 586)
    if locate(session, frame, LEVEL_BONUS):
        next_button = locate(session, frame, LEVEL_NEXT)
        if next_button:
            return "升级", next_button
        if locate(session, frame, LEVEL_UP):
            return "升级", (640, 419)
    return None


def clear_popups(session, frame, recapture):
    clicks = 0
    pending = 0
    while match := popup_action(session, frame):
        name, position = match
        if not session.alive():
            return None
        if clicks >= 8 or pending >= 4:
            raise RuntimeError(f"保护逻辑 · {name}弹窗未能安全关闭")
        if position:
            if not session.post_click(*position).wait().succeeded:
                raise RuntimeError(f"保护逻辑 · {name}弹窗点击失败")
            clicks += 1
            pending = 0
            flows.log(f"保护逻辑 · 已处理{name}弹窗")
        else:
            pending += 1
        time.sleep(0.9)
        frame = recapture()
    return frame
