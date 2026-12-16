"""Exercise the real MaaFramework Agent RPC with a replay controller and zero device input."""

import argparse
import os
import subprocess
import sys
import time
from pathlib import Path

import cv2
import numpy as np
from maa.agent_client import AgentClient
from maa.controller import CustomController
from maa.resource import Resource
from maa.tasker import Tasker


MOBILE = Path(__file__).resolve().parents[1] / "mobile"


class ReplayController(CustomController):
    def __init__(self, home):
        super().__init__()
        self.home = home
        random = np.random.default_rng(0)
        self.title = random.integers(100, 160, size=(720, 1280, 3), dtype=np.uint8)
        template = cv2.imread(str(MOBILE / "resource/image/touch_to_start.png"))
        h, w = template.shape[:2]
        self.title[576:576 + h, 468:468 + w] = template
        self.frame = self.title
        self.clicks = []

    def connect(self):
        return True

    def request_uuid(self):
        return "scsp-replay"

    def get_features(self):
        return 0

    def start_app(self, intent):
        return intent.startswith("com.bandainamcoent.shinycolorsprism/")

    def screencap(self):
        return self.frame

    def click(self, x, y):
        self.clicks.append((x, y))
        self.frame = self.home
        return True

    def unused_input(self, *args):
        return False

    stop_app = swipe = touch_down = touch_move = touch_up = unused_input
    click_key = input_text = key_down = key_up = unused_input


def smoke(home_path: Path):
    home = cv2.imread(str(home_path))
    if home is None:
        raise ValueError(f"Cannot read replay image {home_path}")
    controller = ReplayController(cv2.resize(home, (1280, 720), interpolation=cv2.INTER_AREA))
    assert controller.post_connection().wait().succeeded
    resource = Resource()
    assert resource.post_bundle(MOBILE / "resource").wait().succeeded
    tasker = Tasker()
    tasker.bind(resource, controller)
    assert tasker.inited

    agent = AgentClient()
    assert agent.bind(resource) and agent.register_sink(resource, controller, tasker)
    assert agent.set_timeout(20_000)
    env = os.environ.copy()
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONPATH"] = os.pathsep.join([str(MOBILE / "agent"), os.environ.get("PYTHONPATH", "")])
    assert env.get("MAAFW_BINARY_PATH"), "Set MAAFW_BINARY_PATH to the MaaFramework library directory"
    command = [sys.executable, "-u", "-c", (
        "import main; "
        "main.AndroidSession.alive = lambda self: not self.tasker.stopping; "
        "main.main()"
    ), agent.identifier]
    server = subprocess.Popen(command, env=env)
    try:
        time.sleep(0.4)
        assert server.poll() is None and agent.connect(), "Agent failed to connect"
        assert tasker.post_task("ScspTitle").wait().succeeded and not controller.clicks
        assert tasker.post_task("ScspLogin").wait().succeeded
        assert len(controller.clicks) == 1, controller.clicks
        assert tasker.post_task("ScspLogin").wait().succeeded and len(controller.clicks) == 1
        assert tasker.post_task("ScspTitle").wait().failed and len(controller.clicks) == 1
        print("Agent RPC replay passed: title, login, and idempotent login on an Android home frame")
    finally:
        if agent.connected:
            agent.disconnect()
        try:
            server.wait(timeout=5)
        except subprocess.TimeoutExpired:
            server.terminate()
            server.wait(timeout=5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("home_screenshot", type=Path)
    smoke(parser.parse_args().home_screenshot)
