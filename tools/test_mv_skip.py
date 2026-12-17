import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, call, patch

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mobile/agent"))
import platform_workflows as live
import reward_workflow as rewards


class MvTests(unittest.TestCase):
    def simulate(self, frames):
        session = Mock()
        session.capture.side_effect = frames
        session.alive.side_effect = [True] * len(frames) + [False]
        session.post_click.return_value.wait.return_value.succeeded = True

        def locate(_, frame, spec):
            if frame == spec[0]:
                return (1231, 52)

        with patch.object(live, "locate", side_effect=locate), patch.object(live.time, "sleep"), \
                patch.object(live.flows, "log"), patch.object(live, "return_from_mv", return_value=(True, "done")):
            result = live.skip_mv(session, lambda _: False, {"coord": (640, 360)},
                                  {"template": ["ff"], "threshold": [0.75], "roi": [[]]})
        return result[0], session.post_click.call_args_list

    def test_visible_immediate(self):
        self.assertEqual(self.simulate(["ff", live.SONG_LIST[0]]), (True, [call(1231, 52)]))

    def test_hidden_then_loading(self):
        self.assertEqual(self.simulate([live.MV_UNIT[0], "movie", "ff", "loading", live.SONG_LIST[0]]),
                         (True, [call(640, 360), call(1231, 52)]))

    def test_list_alone_is_not_success(self):
        self.assertEqual(self.simulate([live.SONG_LIST[0]]), (False, []))

    def test_limited_row_requires_event_below_badge(self):
        frame = np.zeros((720, 1280, 3), dtype=np.uint8)
        frame[409:431, 222:252] = (120, 48, 240)
        session = Mock(viewport=None)
        with patch.object(rewards, "locate", return_value=(80, 420)):
            self.assertFalse(rewards.limited_badge(session, frame))
        with patch.object(rewards, "locate", return_value=(80, 510)):
            self.assertTrue(rewards.limited_badge(session, frame))
            frame[:] = 0
            self.assertFalse(rewards.limited_badge(session, frame))

    def test_daily_badge(self):
        session = Mock(viewport=None)
        frame = np.zeros((720, 1280, 3), dtype=np.uint8)
        frame[100:186, 15:270] = (248, 204, 96)
        frame[126:156, 220:254] = (152, 109, 238)
        session.capture.return_value = frame
        with patch.object(rewards, "locate", return_value=(121, 141)):
            self.assertTrue(rewards.open_tab(session, rewards.DAILY))
        session.post_click.assert_not_called()
