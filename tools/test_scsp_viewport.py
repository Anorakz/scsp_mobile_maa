"""Check controller geometry independently of a running game."""
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mobile/agent"))
import exchange_workflow as exchange
import game_ui
import popups
import reward_workflow as rewards
from viewport import Viewport, capture_view, docked


class ViewportTests(unittest.TestCase):
    def test_landscape_retarget(self):
        for initial, scaled, method, value in (
            ((720, 720), (1280, 1280), "long", 1280),
            ((720, 823), (1120, 1280), "long", 1280),
            ((1080, 2520), (720, 1680), "short", 720),
            ((900, 2300), (720, 1840), "short", 720),
            ((1080, 3840), (720, 2560), "short", 720),
            ((720, 960), (960, 1280), "long", 1280),
            ((1080, 1920), (720, 1280), "short", 720),
            ((720, 1152), (800, 1280), "long", 1280),
            ((1080, 2160), (720, 1440), "short", 720),
            ((864, 1872), (720, 1560), "short", 720),
            ((900, 2000), (720, 1600), "short", 720),
        ):
            controller = Mock()
            controller.post_screencap.return_value.wait.return_value.get.side_effect = [
                np.zeros((*shape, 3), dtype=np.uint8) for shape in (initial, scaled)
            ]
            vp, _ = capture_view(controller)
            self.assertEqual(vp.frame.shape, (720, 1280, 3))
            getattr(controller, f"set_screenshot_target_{method}_side").assert_called_once_with(value)

    def test_no_input_frame_on_failure_or_rotation(self):
        controller = Mock()
        job = controller.post_screencap.return_value.wait.return_value
        for image in (None, np.zeros((1280, 720, 3)), np.zeros((720, 1280)),
                      np.zeros((720, 2561, 3))):
            job.get.return_value = image
            self.assertIsNone(capture_view(controller)[0])

    def test_edge_and_center_clicks(self):
        for w, h in ((1280, 720), (1280, 800), (1280, 960), (1440, 720),
                     (1560, 720), (1600, 720), (1561, 720), (1280, 1120),
                     (1280, 1280), (1680, 720), (1840, 720), (2560, 720)):
            vp = Viewport(np.zeros((h, w, 3), dtype=np.uint8))
            s = SimpleNamespace(viewport=vp)
            for name, x, y, expected in (
                ("jp_prod_menu.png", 1237, 39, (w-43, 39)),
                ("mv_back_button.png", 46, 673, (46, h-47)),
                ("jp_claim_gift_home.png", 1154, 528, (w-126, h-192)),
            ):
                spec = (name, 0.9, [x-10, y-10, 20, 20])
                with patch.object(game_ui.flows, "_mv_match", return_value=(True, expected, 1)) as match:
                    center = game_ui.locate(s, vp.frame, spec)
                    self.assertEqual(match.call_args.args[-1][:2], [v-10 for v in expected])
                    self.assertTrue(vp.contains(*center))
                    self.assertEqual(vp.point(*center), expected)
            self.assertEqual(vp.point(640, 360), (w//2, h//2))
            self.assertFalse(vp.contains(-vp.cx-1, 0))
            vp.image[15, w-13] = 255
            self.assertEqual(docked(s, vp.frame, "rt")[15, 1267, 0], 255)

    def test_season_full_label_fallback(self):
        session = Mock()
        vp = Viewport(np.zeros((1120, 1280, 3), dtype=np.uint8))
        session.viewport = vp
        session.capture.return_value = vp.frame
        def select(_, button, checks):
            self.assertEqual(checks, (rewards.MISSION,))
            if button == rewards.SEASON_LABEL:
                vp.image[222:246, 223:250] = (237, 194, 91)
                return True
            return False

        with patch.object(rewards, "locate", return_value=(124, 234 - vp.cy)), \
             patch.object(rewards, "verified_click", side_effect=select) as click:
            self.assertTrue(rewards.open_tab(session, rewards.SEASON))
            self.assertEqual([c.args[1] for c in click.call_args_list],
                             [rewards.SEASON[1], rewards.SEASON_LABEL])

    def test_season_label_needs_selected_row(self):
        session = Mock()
        vp = Viewport(np.zeros((720, 1440, 3), dtype=np.uint8))
        session.viewport = vp
        session.capture.return_value = vp.frame
        with patch.object(rewards, "locate", return_value=(124, 234)), \
             patch.object(rewards, "verified_click", return_value=False), patch.object(rewards.time, "sleep"):
            self.assertFalse(rewards.open_tab(session, rewards.SEASON))
            vp.image[222:246, 223:250] = (237, 194, 91)
            self.assertTrue(rewards.open_tab(session, rewards.SEASON))

    def test_event_tab_follows_inserted_rows_on_square_and_ultrawide(self):
        for w, h in ((1280, 1280), (2560, 720)):
            for y in (420, 514):
                session = Mock()
                vp = Viewport(np.zeros((h, w, 3), dtype=np.uint8))
                session.viewport = vp
                session.capture.return_value = vp.frame
                with patch.object(rewards, "locate", return_value=(77-vp.cx, y-vp.cy)), \
                     patch.object(rewards, "verified_click", return_value=False), patch.object(rewards.time, "sleep"):
                    self.assertFalse(rewards.open_tab(session, rewards.EVENT))
                    vp.image[y-10:y+10, 223:250] = (245, 197, 86)
                    self.assertTrue(rewards.open_tab(session, rewards.EVENT))

    def test_money_tab_requires_selected_background(self):
        for width, height in ((1280, 720), (1600, 720), (1280, 960)):
            vp = Viewport(np.zeros((height, width, 3), dtype=np.uint8))
            session = SimpleNamespace(viewport=vp)
            with patch.object(exchange, "locate", return_value=(65, 125)):
                self.assertFalse(exchange.is_money_page(session, vp.frame))
                vp.image[105:145, 130:190] = (235, 195, 102)
                self.assertTrue(exchange.is_money_page(session, vp.frame))

    def test_gift_entry_recovers_from_story_once(self):
        session = Mock()
        session.capture.return_value = "home"
        def locate(_, page, spec):
            return (1154, 528) if page == "home" and spec == rewards.GIFT_HOME else None

        with patch.object(rewards, "locate", side_effect=locate), \
             patch.object(rewards, "wait_for", side_effect=[
                 (1154, 528), rewards.STORY_PAGE, (1154, 528), rewards.STORY_PAGE,
             ]), patch.object(rewards, "return_home", return_value=True) as back, \
             patch.object(rewards.time, "sleep"):
            self.assertFalse(rewards.collect_gifts(session, lambda page: page == "home"))
            back.assert_called_once()
            self.assertEqual(session.post_click.call_count, 2)

    def test_notice_requires_both_controls(self):
        with patch.object(popups, "locate", side_effect=lambda s, frame, spec: frame.get(spec[0])):
            frame = {popups.NOTICE_CLOSE[0]: (640, 626)}
            self.assertIsNone(popups.popup_action(None, frame))
            frame[popups.NOTICE[0]] = (370, 74)
            self.assertEqual(popups.popup_action(None, frame)[1], (640, 626))
            del frame[popups.NOTICE_CLOSE[0]]
            self.assertIsNone(popups.popup_action(None, frame)[1])
