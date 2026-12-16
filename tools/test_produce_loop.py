"""Check the ST threshold and potion budget across whole produce tasks."""

import json
import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

MOBILE = Path(__file__).resolve().parents[1] / "mobile"
sys.path.insert(0, str(MOBILE / "agent"))

import produce_workflow as produce
import platform_workflows as live
from task_options import PlayOptions, ProduceOptions, RecoveryOption, read_play_options, read_produce_options


class ProduceLoopTests(unittest.TestCase):
    def test_inherit_skips_empty_and_unreadable_counts(self):
        def locate(session, frame, rule):
            if rule == produce.INHERIT:
                return (640, 62)
            return (rule[2][0] + 73, 311)

        with patch.object(produce, "locate", side_effect=locate), patch.object(
            produce, "read_integer", side_effect=[None, 0, 2],
        ):
            self.assertEqual(produce.available_inherit_card(Mock(), Mock()), (714, 251))

    def test_inherit_rejects_unrelated_pages(self):
        with patch.object(produce, "locate", return_value=None), patch.object(produce, "read_integer") as read:
            self.assertIsNone(produce.available_inherit_card(Mock(), Mock()))
            read.assert_not_called()

    def test_play_repeats_only_after_settlement_and_refills_once(self):
        options = PlayOptions(rounds=5, recovery=RecoveryOption("full"))
        done = (True, "PLAY_COMPLETE")
        empty = (True, "PLAY_SKIPPED_LB_EMPTY")
        with patch.object(live, "play_round", side_effect=[done, done, empty]) as play:
            self.assertEqual(live.run_play({}, Mock(), Mock(), options), empty)
        self.assertEqual([c.args[-1].recovery.target for c in play.call_args_list], ["full", "off", "off"])

    def test_play_never_retries_an_unverified_settlement(self):
        failure = (False, "PLAY_SETTLEMENT_UNVERIFIED")
        with patch.object(live, "play_round", return_value=failure) as play:
            self.assertEqual(live.run_play({}, Mock(), Mock(), PlayOptions(rounds=3)), failure)
        play.assert_called_once()

    def test_play_round_count_is_bounded_and_defaults_to_one(self):
        context = Mock()
        context.get_node_data.return_value = {}
        self.assertEqual(read_play_options(context).rounds, 1)
        for raw in ("0", "21", "-1"):
            context.get_node_data.side_effect = lambda node: {"attach": {"value": raw}} if node == "ScspPlayRounds" else {}
            with self.assertRaises(ValueError):
                read_play_options(context)

    def test_verified_low_st_on_hub_needs_no_recovery_window(self):
        session = Mock()
        with (
            patch.object(produce, "read_balance", return_value=4) as read,
            patch.object(produce, "verified_click") as click,
        ):
            self.assertEqual(produce.checked_st(session), 4)
        read.assert_called_once_with(session, produce.HUB, produce.HUB_ST, produce.ST_RECOVERY.cap)
        click.assert_not_called()

    def test_failed_audition_is_settled_before_rechecking_st(self):
        session = Mock()
        session.capture.side_effect = ["failure", "failure", "idol_results", "home"]
        phases = {
            "failure": (produce.FINISH_NEXT, produce.AUDITION),
            "idol_results": (produce.AUDITION_NEXT, produce.AUDITION),
        }
        with (
            patch.object(produce, "progress_button", side_effect=lambda _, frame: phases.get(frame)),
            patch.object(produce, "verified_click", return_value=True) as click,
            patch.object(produce, "locate", return_value=None),
            patch.object(produce.flows, "save_probe_frame"),
            patch.object(produce.time, "sleep"),
        ):
            result = produce.finish_produce(session, lambda frame: frame == "home", max_clicks=6, timeout=1)
        self.assertEqual(result, (True, "PRODUCE_COMPLETE"))
        self.assertEqual([args[1] for args, _ in click.call_args_list], [produce.FINISH_NEXT, produce.AUDITION_NEXT])

    def run_loop(self, balances, recovery, *, resume=False):
        session = Mock()
        options = ProduceOptions(recovery=recovery)
        with (
            patch.object(produce, "open_hub", return_value=True),
            patch.object(produce, "checked_st", side_effect=balances),
            patch.object(produce, "leave_setup", return_value=True) as leave,
            patch.object(produce, "refill_to_target", return_value=True) as refill,
            patch.object(produce, "run_round", return_value=(True, "PRODUCE_COMPLETE")) as round_,
            patch.object(produce, "complete_round", return_value=(True, "PRODUCE_COMPLETE")),
        ):
            result = produce.run_produce({}, session, Mock(), options, resume=resume)
        return result, round_.call_count, refill.call_count, leave.call_count

    def test_no_potions_runs_at_ten_st_and_stops_after_reading_nine(self):
        result = self.run_loop([30, 10, 9], RecoveryOption("off"))
        self.assertEqual(result, ((True, "PRODUCE_ST_BELOW_10"), 2, 0, 1))

    def test_a_missing_reading_cannot_complete_the_task(self):
        result = self.run_loop([14, None], RecoveryOption("off"))
        self.assertEqual(result, ((False, "ST_BALANCE_UNVERIFIED"), 1, 0, 0))

    def test_top_up_and_fallback_have_one_budget_per_task(self):
        full = self.run_loop([0, 29, 19, 9], RecoveryOption("full"))
        self.assertEqual(full, ((True, "PRODUCE_ST_BELOW_10"), 2, 1, 1))
        fallback = self.run_loop([2, 12, 2], RecoveryOption())
        self.assertEqual(fallback, ((True, "PRODUCE_ST_BELOW_10"), 1, 1, 1))

    def test_resume_runs_until_the_same_threshold(self):
        result = self.run_loop([20, 10, 0], RecoveryOption("off"), resume=True)
        self.assertEqual(result, ((True, "PRODUCE_ST_BELOW_10"), 2, 0, 1))

    def test_setup_reconnect_does_not_reset_the_potion_budget(self):
        session = Mock()
        reconnect = Mock(return_value=True)
        options = ProduceOptions(recovery=RecoveryOption("full"))
        with (
            patch.object(produce, "open_hub", return_value=True),
            patch.object(produce, "checked_st", side_effect=[20, 25, 25, 5]),
            patch.object(produce, "leave_setup", return_value=True),
            patch.object(produce, "refill_to_target", return_value=True) as refill,
            patch.object(produce, "run_round", side_effect=[produce.SetupConnectionError, (True, "")]) as round_,
        ):
            result = produce.run_produce({}, session, Mock(), options, reconnect=reconnect)
        self.assertEqual(result, (True, "PRODUCE_ST_BELOW_10"))
        self.assertEqual(round_.call_count, 2)
        reconnect.assert_called_once_with()
        refill.assert_called_once()

    def test_play_with_zero_lb_skips_without_selecting_a_song_or_recovering(self):
        session = Mock()
        marker = Mock()
        cfg = {"flow": {"play": {"steps": [{}, {}, {}]}}}
        options = PlayOptions(recovery=RecoveryOption("off"))
        with (
            patch.object(live, "enter_song_list", return_value=True),
            patch.object(live, "read_balance", return_value=0),
            patch.object(live, "return_from_live_list", return_value=True),
            patch.object(live, "select_song") as select_song,
            patch.object(live, "recover_one_potion") as recover,
        ):
            self.assertEqual(live.run_play(cfg, session, marker, options), (True, "PLAY_SKIPPED_LB_EMPTY"))
        select_song.assert_not_called()
        recover.assert_not_called()

    def test_interface_turns_off_potions_for_both_tasks(self):
        options = json.loads((MOBILE / "interface.json").read_text(encoding="utf-8"))["option"]
        for key, read_options in (("PlayRecovery", read_play_options), ("ProduceRecovery", read_produce_options)):
            off = next(case for case in options[key]["cases"] if case["name"] == "Off")
            context = Mock()
            context.get_node_data.side_effect = off["pipeline_override"].get
            recovery = read_options(context).recovery
            self.assertFalse(recovery.top_up)
            self.assertFalse(recovery.fallback)


if __name__ == "__main__":
    unittest.main()
