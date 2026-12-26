"""SCSP uses a centered 1280x720 canvas with independently docked controls."""

import numpy as np


# The remaining templates, including payment and recovery dialogs, stay centered.
DOCKS = {
    "lt": """main_menu_title prod_hub_title prod_episode prod_idol prod_support prod_final
        prod_finish_header prod_done_title prod_hard_on exchange_page exchange_money_tab
        exchange_money_tab_off claim_mission_title claim_mission_daily_on claim_mission_daily_off
        claim_mission_main_on claim_mission_main_off claim_mission_event_on claim_mission_event_off
        claim_mission_season_on claim_mission_season_off claim_mission_season_label story_page_title mv_unit song_select_title""",
    "rt": "prod_menu main_menu_close prod_hub_topup",
    "rb": """loading_caption home_live_label claim_gift_home claim_mission_home exchange_home prod_idol_ok
        prod_start prod_auto_on prod_cost prod_st_amount10 prod_audition_next prod_finish_next
        prod_done prod_memorial mv_watch mv_start event_live_entry event_medal_gacha popup_daily_refresh""",
    "cb": "prod_episode_prev prod_episode_next prod_episode_lock prod_st10",
    "lc": "prod_unit_prev",
    "rc": "prod_unit_next_visible",
}
ANCHOR = {f"jp_{name}.png": dock for dock, names in DOCKS.items() for name in names.split()}
ANCHOR["mv_back_button.png"] = "lb"
ANCHOR["mv_ff_button.png"] = "rt"
ANCHOR["play_decide_button.png"] = "rb"
ANCHOR["jp_song_list_top.png"] = "cb"


class Viewport:
    """Keep all input in Maa controller units. Only Maa scales to physical pixels."""

    def __init__(self, image):
        self.image = image
        self.height, self.width = image.shape[:2]
        self.cx, self.cy = self.origin("cc")
        self.frame = self.view("cc")

    def origin(self, dock):
        dx, dy = self.width - 1280, self.height - 720
        return ("lcr".index(dock[0]) * dx // 2, "tcb".index(dock[1]) * dy // 2)

    def view(self, dock):
        x, y = self.origin(dock)
        return np.ascontiguousarray(self.image[y:y+720, x:x+1280])

    def point(self, x, y):
        return x + self.cx, y + self.cy

    def contains(self, x, y):
        px, py = self.point(x, y)
        return 0 <= px < self.width and 0 <= py < self.height


def capture_view(controller):
    # Preserve native template detail on tablets by asking Maa to scale by
    # width instead of upsampling a second time in Python. Recheck on rotation.
    for attempt in range(2):
        job = controller.post_screencap().wait()
        image = job.get() if job.succeeded else None
        shape = getattr(image, "shape", ())
        if len(shape) != 3 or shape[2] != 3:
            break
        h, w = shape[:2]
        if h <= 0 or w < h or w * 9 > 32 * h:
            break
        if (w == 1280 and h >= 720) or (h == 720 and w >= 1280):
            return Viewport(image), shape
        if attempt:
            break
        if w * 9 < h * 16:
            controller.set_screenshot_target_long_side(1280)
        else:
            controller.set_screenshot_target_short_side(720)
    return None, shape


def docked(session, frame, dock):
    vp = getattr(session, "viewport", None)
    if isinstance(vp, Viewport) and frame is vp.frame:
        return vp.view(dock)
    return frame


def relative(session, x, y, dock):
    vp = getattr(session, "viewport", None)
    if isinstance(vp, Viewport):
        ox, oy = vp.origin(dock)
        return x + ox - vp.cx, y + oy - vp.cy
    return x, y
