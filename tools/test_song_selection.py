"""The game's search dialog remembers its last selected tab."""

import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mobile" / "agent"))

import live_selection as live


class SongSelectionTests(unittest.TestCase):
    def test_sort_tab_switches_to_verified_keyword_search(self):
        sort = (live.SEARCH_TITLE, live.SEARCH_FILTER_TAB)
        keyword = (live.SEARCH_TITLE, live.SEARCH_KEY)
        self.check_search([sort, keyword], expect_click=True)

    def test_keyword_search_needs_no_tab_click(self):
        self.check_search([(live.SEARCH_TITLE, live.SEARCH_KEY)], expect_click=False)

    def check_search(self, states, *, expect_click):
        session = Mock()
        session.capture.side_effect = (tuple(visible[0] for visible in state) for state in states)
        with (
            patch.object(live, "locate", side_effect=lambda _, frame, spec: spec[0] in frame),
            patch.object(live, "verified_click", return_value=True) as click,
        ):
            self.assertTrue(live.open_keyword_search(session))
            if expect_click:
                click.assert_called_once_with(session, live.SEARCH_FILTER_TAB, [live.SEARCH_TITLE])
            else:
                click.assert_not_called()
