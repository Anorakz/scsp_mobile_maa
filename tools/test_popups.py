"""Verify the popup guard's positive matches and its no-click cases."""

import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mobile" / "agent"))

import popups


class PopupGuardTests(unittest.TestCase):
    def setUp(self):
        self.session = Mock()
        self.session.post_click.return_value.wait.return_value.succeeded = True
        patcher = patch.object(popups, "locate", side_effect=lambda session, frame, template: frame.get(template[0]))
        patcher.start()
        self.addCleanup(patcher.stop)
        patcher = patch.object(popups.time, "sleep")
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_known_popups_use_their_own_targets_and_refresh(self):
        daily = {popups.DAILY[0]: (800, 85), popups.DAILY_REFRESH[0]: (1140, 681)}
        level = {popups.LEVEL_UP[0]: (640, 80), popups.LEVEL_BONUS[0]: (640, 419)}
        reward = {popups.REWARD[0]: (640, 64), popups.REWARD_CLOSE[0]: (640, 626)}
        frames = iter((level, reward, {}))
        self.assertEqual(popups.clear_popups(self.session, daily, lambda: next(frames)), {})
        self.assertEqual(
            [call.args for call in self.session.post_click.call_args_list],
            [(830, 586), (640, 419), (640, 626)],
        )

    def test_incomplete_signup_or_unrecognized_payment_screen_is_left_alone(self):
        before = {popups.DAILY[0]: (800, 85), "payment": (640, 626)}
        self.assertIs(popups.clear_popups(self.session, before, Mock()), before)
        self.session.post_click.assert_not_called()

    def test_birthday_needs_banner_and_gift(self):
        frame = {popups.BIRTHDAY[0]: (800, 80)}
        self.assertIsNone(popups.popup_action(self.session, frame))
        frame[popups.BIRTHDAY_GIFT[0]] = (827, 525)
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: {}), {})
        self.session.post_click.assert_called_once_with(800, 80)

    def test_download_requires_title_option_and_readback_before_confirming(self):
        frame = {popups.DOWNLOAD_OK[0]: (768, 562), popups.DOWNLOAD_LAZY[0]: (478, 426)}
        self.assertIsNone(popups.popup_action(self.session, frame))
        frame[popups.DOWNLOAD_TITLE[0]] = (640, 130)
        selected = {**frame, popups.DOWNLOAD_SELECTED[0]: (345, 442)}
        frames = iter((selected, {}))
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: next(frames)), {})
        self.assertEqual([c.args for c in self.session.post_click.call_args_list], [(478, 426), (768, 562)])

    def test_download_missing_radio_never_confirms_bulk(self):
        frame = {popups.DOWNLOAD_OK[0]: (768, 562), popups.DOWNLOAD_LAZY[0]: (478, 426),
                 popups.DOWNLOAD_TITLE[0]: (640, 130)}
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: {}), {})
        self.session.post_click.assert_called_once_with(478, 426)

    def test_reward_title_without_close_never_clicks(self):
        frame = {popups.REWARD[0]: (640, 64)}
        with self.assertRaisesRegex(RuntimeError, "未能安全关闭"):
            popups.clear_popups(self.session, frame, lambda: frame)
        self.session.post_click.assert_not_called()

    def test_expiry_only_closes_the_notice_and_never_opens_gacha(self):
        frame = {popups.EXPIRY_CLOSE[0]: (640, 626), "gacha": (925, 227)}
        self.assertIsNone(popups.popup_action(self.session, frame))
        frame[popups.EXPIRY[0]] = (640, 64)
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: {}), {})
        self.session.post_click.assert_called_once_with(640, 626)

    def test_event_help_requires_its_own_title_and_close(self):
        close = (640, 626)
        frame = {popups.EVENT_LIVE_HELP_CLOSE[0]: close}
        self.assertIsNone(popups.popup_action(self.session, frame))
        frame[popups.EVENT_LIVE_HELP[0]] = (625, 120)
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: {}), {})
        self.session.post_click.assert_called_once_with(*close)

    def test_live_level_up_requires_status_bonus_and_tap_to_next(self):
        next_button = (640, 652)
        level = {popups.LEVEL_NEXT[0]: next_button}
        self.assertIsNone(popups.popup_action(self.session, level))
        level[popups.LEVEL_BONUS[0]] = (640, 419)
        self.assertEqual(popups.clear_popups(self.session, level, lambda: {}), {})
        self.session.post_click.assert_called_once_with(*next_button)

    def test_vocal_offer_only_uses_the_verified_later_button(self):
        frame = {popups.VOCAL_UNLOCK[0]: (640, 48), "unlock_purchase": (770, 650)}
        with self.assertRaisesRegex(RuntimeError, "未能安全关闭"):
            popups.clear_popups(self.session, frame, lambda: frame)
        self.session.post_click.assert_not_called()
        frame[popups.VOCAL_LATER[0]] = (511, 651)
        self.assertEqual(popups.clear_popups(self.session, frame, lambda: {}), {})
        self.session.post_click.assert_called_once_with(511, 651)


if __name__ == "__main__":
    unittest.main()
