"""Check the bounded greedy plan independently of Android input."""

import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mobile" / "agent"))

from potion_recovery import (
    LB_RECOVERY, RECEIPT_CLOSE, RECOVERY_CONFIRM, RECOVERY_RECEIPT, ST_RECOVERY,
    confirm_potions, finish_recovery, greedy_potions, item_meter,
)


class GreedyPotionTests(unittest.TestCase):
    def test_prefers_larger_potions_with_inventory_limits(self):
        self.assertEqual(greedy_potions(15, 166, {10: 20, 25: 1, 100: 2}), {100: 1, 25: 1, 10: 2})

    def test_does_not_use_a_potion_larger_than_the_remaining_gap(self):
        self.assertEqual(greedy_potions(74, 100, {10: 3, 25: 1, 100: 1}), {25: 1})
        self.assertEqual(greedy_potions(95, 100, {10: 3, 25: 1}), {})

    def test_lb_plan_is_bounded_by_target_and_stock(self):
        self.assertEqual(greedy_potions(12, 20, {1: 19}), {1: 8})
        self.assertEqual(greedy_potions(12, 20, {1: 3}), {1: 3})
        self.assertEqual(greedy_potions(24, 20, {1: 30}), {})
        self.assertEqual(greedy_potions(6, 20, {1: 15, 3: 1}), {3: 1, 1: 11})

    @patch("potion_recovery.find_text")
    def test_preview_still_requires_the_planned_increase_if_ocr_misses_the_arrow(self, find_text):
        find_text.return_value = [SimpleNamespace(text="4747/100")]
        self.assertEqual(item_meter(None, None, ST_RECOVERY), (47, 47))
        find_text.return_value = [SimpleNamespace(text="4757/100")]
        self.assertEqual(item_meter(None, None, ST_RECOVERY, 10), (47, 57))
        self.assertIsNone(item_meter(None, None, ST_RECOVERY, 25))

    @patch("potion_recovery.wait_for", side_effect=lambda session, read, timeout: read(session.capture()))
    @patch("potion_recovery.locate", side_effect=lambda session, frame, spec: frame.get(spec[0]))
    @patch("potion_recovery.find_text")
    def test_final_confirmation_requires_its_title_and_a_preview_within_target(self, find_text, locate, wait):
        session = Mock()
        session.post_click.return_value.wait.return_value.succeeded = True
        frame = {LB_RECOVERY.use[0]: (768, 626)}
        session.capture.return_value = frame
        find_text.return_value = [SimpleNamespace(text="6▶20/20")]
        self.assertFalse(confirm_potions(session, LB_RECOVERY, 14, 20))
        frame[RECOVERY_CONFIRM[0]] = (640, 64)
        self.assertFalse(confirm_potions(session, LB_RECOVERY, 14, 19))
        self.assertFalse(confirm_potions(session, LB_RECOVERY, 12, 20))
        session.post_click.assert_not_called()
        self.assertTrue(confirm_potions(session, LB_RECOVERY, 14, 20))
        session.post_click.assert_called_once_with(768, 626, item_recovery=True)

    @patch("potion_recovery.wait_for", side_effect=lambda session, read, timeout: read(session.capture()))
    @patch("potion_recovery.locate", side_effect=lambda session, frame, spec: frame.get(spec[0]))
    @patch("potion_recovery.find_text")
    @patch("potion_recovery.verified_click", return_value=True)
    @patch("potion_recovery.close_recovery", return_value=True)
    def test_recovery_checks_receipt_before_closing_it(self, close, click, find_text, locate, wait):
        session = Mock()
        session.post_click.return_value.wait.return_value.succeeded = True
        session.capture.side_effect = [
            {RECOVERY_CONFIRM[0]: (640, 64), LB_RECOVERY.use[0]: (768, 626)},
            {RECOVERY_RECEIPT[0]: (640, 201)},
        ]
        find_text.return_value = [SimpleNamespace(text="6▶20/20")]
        self.assertTrue(finish_recovery(session, LB_RECOVERY, "team", 14, 20))
        click.assert_called_once_with(session, RECEIPT_CLOSE, [RECOVERY_RECEIPT], item_recovery=True)
        close.assert_called_once_with(session, LB_RECOVERY, "team")


if __name__ == "__main__":
    unittest.main()
