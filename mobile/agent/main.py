"""Run the portable SCSP flows inside MaaFwApp's Android agent process."""

import json
import os
import subprocess
import sys
import time
import traceback
from pathlib import Path
from types import SimpleNamespace

from maa.agent.agent_server import AgentServer
from maa.custom_action import CustomAction
from maa.library import Library
from maa.pipeline import JRecognitionType, JTemplateMatch

from viewport import capture_view, docked
import exchange_workflow
import flows
import platform_workflows
import produce_workflow
import reward_workflow
from game_ui import locate, verified_click
from live_selection import LIVE_TEAM, SEARCH_TITLE, SONG_LIST, dismiss_search
from popups import clear_popups, recover_connection
from potion_recovery import dismiss_recovery, is_recovery_screen
from task_options import read_play_options, read_produce_options


GAME_PACKAGE = "com.bandainamcoent.shinycolorsprism"
TITLE_LOGO = ("jp_title_logo.png", 0.92, [354, 395, 490, 89])
TITLE_PRISM = ("jp_title_prism.png", 0.94, [472, 478, 408, 47])
TITLE_BUTTON_CENTER = (640, 587)
LOADING_CAPTION = ("jp_loading_caption.png", 0.78, [823, 610, 419, 110])
AUTOMATIC_FLOWS = {
    "mv": platform_workflows.run_mv,
    "play": platform_workflows.run_play,
    "produce": produce_workflow.run_produce,
}
READY_STATES = {
    "PRODUCE_RESUME", "PRODUCE_HUB", "PLAY_RESUME", "PLAY_SONG_READY", "MV_SONG_READY", "MV_UNIT_READY",
    "REWARDS_READY", "EXCHANGE_READY", "LIVE_EVENT_READY",
}


class RecognitionJob:
    """Present a synchronous Context result through the desktop recognizer's job API."""

    def __init__(self, recognition):
        self.node = SimpleNamespace(recognition=recognition)

    def wait(self):
        return self

    def get(self):
        return SimpleNamespace(node_id_list=[self.node])


class AndroidSession:
    def __init__(self, context, *, guard_popups=False):
        self.context = context
        self.tasker = context.tasker
        self.controller = self.tasker.controller
        self.frame_valid = False
        self.pid_check_at = 0.0
        self.game_running = False
        self.guard_popups = guard_popups
        self.viewport = None

    def alive(self):
        if self.tasker.stopping:
            return False
        now = time.monotonic()
        if now >= self.pid_check_at:
            self.pid_check_at = now + 2.5
            try:
                result = subprocess.run(
                    ["/system/bin/pidof", GAME_PACKAGE], capture_output=True, timeout=3,
                )
            except (OSError, subprocess.TimeoutExpired) as exc:
                flows.log(f"获取游戏进程状态失败 · {exc}", "WARN")
                self.game_running = False
            else:
                self.game_running = result.returncode == 0 and bool(result.stdout.strip())
        return self.game_running

    def launch(self):
        self.frame_valid = False
        self.pid_check_at = 0.0
        action = self.context.run_action("ScspLaunch")
        return action is not None and action.success

    def stop_game(self):
        action = self.context.run_action("ScspStopGame")
        return action is not None and action.success

    def raw_screencap(self):
        self.frame_valid = False
        self.viewport, shape = capture_view(self.controller)
        self.frame_valid = self.viewport is not None
        return RecognitionFrame(self.viewport.frame if self.frame_valid else None, shape)

    def post_screencap(self):
        capture = self.raw_screencap()
        if not self.guard_popups or capture.frame is None:
            return capture
        frame = clear_popups(self, capture.frame, lambda: self.raw_screencap().frame)
        return RecognitionFrame(frame, getattr(frame, "shape", capture.shape))

    def capture(self):
        return self.post_screencap().get()

    def post_click(self, x, y, *, item_recovery=False):
        if not self.can_interact(x, y):
            raise RuntimeError("点击已中止。请确认游戏正在运行且横屏截图有效。")
        if not item_recovery and is_recovery_screen(self, self.viewport.frame):
            raise RuntimeError("补给界面只允许匹配到药剂的操作")
        return self.controller.post_click(*self.viewport.point(x, y))

    def can_interact(self, x, y):
        return self.frame_valid and self.alive() and self.viewport.contains(x, y)

    def post_swipe(self, x1, y1, x2, y2, *, item_recovery=False):
        if not self.can_interact(x1, y1) or not self.can_interact(x2, y2):
            raise RuntimeError("滑动已中止。请确认游戏画面可用。")
        if not item_recovery and is_recovery_screen(self, self.viewport.frame):
            raise RuntimeError("补给界面只允许匹配到药剂的操作")
        return self.controller.post_swipe(*self.viewport.point(x1, y1), *self.viewport.point(x2, y2), 420)

    def replace_input_text(self, text, previous_length):
        if not self.frame_valid or not self.alive():
            return False
        if not self.controller.post_click_key(123).wait().succeeded:  # Android KEYCODE_MOVE_END
            return False
        for _ in range(min(104, previous_length + 4)):
            if not self.controller.post_click_key(67).wait().succeeded:  # Android KEYCODE_DEL
                return False
        return self.controller.post_input_text(text).wait().succeeded

    def post_recognition(self, kind, params, frame):
        # Posting a new Tasker job here would wait on the job executing this callback.
        return RecognitionJob(self.context.run_recognition_direct(kind, params, frame))

    def get_node_detail(self, node):
        return node


class RecognitionFrame:
    def __init__(self, frame, shape):
        self.frame = frame
        self.shape = shape

    def wait(self):
        return self

    def get(self):
        return self.frame


def is_mobile_title(session, frame):
    return bool(
        platform_workflows.locate(session, frame, TITLE_LOGO)
        and platform_workflows.locate(session, frame, TITLE_PRISM)
    )


def recover_task_entry(session, frame):
    if locate(session, frame, SEARCH_TITLE):
        return "选曲搜索" if dismiss_search(session, frame) else None
    if dismiss_recovery(session, frame):
        return "药剂补给"
    if platform_workflows.cancel_play_confirmation(session, frame):
        return "跳过打歌确认"
    if locate(session, frame, produce_workflow.INHERIT):
        return "育成继承选择" if verified_click(
            session, produce_workflow.INHERIT_CANCEL, [produce_workflow.INHERIT],
        ) else None
    if locate(session, frame, produce_workflow.COST_DIALOG):
        return "ST 消耗设置" if verified_click(
            session, produce_workflow.COST_CANCEL, [produce_workflow.COST_DIALOG],
        ) else None
    if platform_workflows.close_live_result(session, frame):
        return "Live 结算"
    if exchange_workflow.leave_exchange_screen(session, frame):
        return "交换所"
    if locate(session, frame, produce_workflow.MENU_PAGE):
        return "主菜单" if verified_click(session, produce_workflow.MENU_CLOSE, [produce_workflow.MENU_PAGE]) else None
    if platform_workflows.event_live_button(session, frame):
        return "活动 Live 首页" if verified_click(
            session, platform_workflows.BACK, [platform_workflows.EVENT_MEDAL, platform_workflows.EVENT_LIVE],
        ) else None
    for page, label in (
        (platform_workflows.STORY_PAGE, "剧情页面"),
        (platform_workflows.MV_UNIT, "MV 编队"), (LIVE_TEAM, "Live 编队"), (SONG_LIST, "选曲列表"),
        (produce_workflow.FINAL, "育成最终确认"), (produce_workflow.SUPPORT, "育成支援"),
        (produce_workflow.IDOL, "育成编队"), (produce_workflow.EPISODE, "育成剧本"),
        (produce_workflow.HUB, "育成入口"),
    ):
        if locate(session, frame, page) and verified_click(session, platform_workflows.BACK, [page]):
            return label
    return None


def wait_for_entry(session, cfg, marker, *, deadline, mode, after_title=False):
    title = flows.build_detection_params(cfg)
    title_roi = title.get("roi")
    params = JTemplateMatch(
        template=title["template"], threshold=[title["threshold"]], method=title["method"],
    )
    if title_roi:
        params.roi = tuple(title_roi)

    loading = cfg["recognition"]["loading_frame"]
    loading_template = cfg["recognition"]["loading_template"]

    # Birthday movies can run past the title-search timeout. Wait for a known page
    # without clicking through arbitrary story scenes or extending the overall budget.
    started = time.monotonic()
    timeout = cfg["flow"]["title_wait_timeout_ms"] / 1000
    load_deadline = min(deadline, started + max(timeout, cfg["flow"]["in_game_verify_max_sec"]))
    deadline = load_deadline if after_title else min(deadline, started + timeout)
    last_shape = ()
    dark_since = None
    recovery_clicks = 0
    retried_connection = False
    while time.monotonic() < deadline and not session.tasker.stopping:
        capture = session.post_screencap()
        last_shape = capture.shape or last_shape
        frame = capture.get()
        if frame is not None:
            sample = frame[96:624:8, 96:1184:8]
            peak = int(sample.max())
            if peak <= 64 and peak - int(sample.min()) <= 6:
                if dark_since is None:
                    dark_since = time.monotonic()
                elif time.monotonic() - dark_since >= 22:
                    return "DARK_STARTUP", None
                time.sleep(cfg["flow"]["rate_limit_ms"] / 1000)
                continue
        dark_since = None
        if frame is not None:
            if locate(session, frame, LOADING_CAPTION):
                # The mobile caption stays bottom-right even on wide screens. Bound
                # the extension to one window, including repeated loading frames.
                deadline = load_deadline
                time.sleep(cfg["flow"]["rate_limit_ms"] / 1000)
                continue
            if not retried_connection and recover_connection(session, frame):
                retried_connection = True
                time.sleep(1.0)
                continue
            if mode == "produce" and produce_workflow.progress_button(session, frame):
                return "PRODUCE_RESUME", None
            if mode == "produce" and locate(session, frame, produce_workflow.HUB) and locate(session, frame, produce_workflow.ENTRY):
                return "PRODUCE_HUB", None
            if mode == "play" and platform_workflows.locate(session, frame, platform_workflows.PLAY_RESULT):
                return "PLAY_RESUME", None
            if mode == "play" and platform_workflows.is_play_song_selection(session, frame):
                return "PLAY_SONG_READY", None
            if mode == "mv" and platform_workflows.is_mv_song_selection(session, frame):
                return "MV_SONG_READY", None
            if mode == "mv" and locate(session, frame, platform_workflows.MV_UNIT):
                return "MV_UNIT_READY", None
            if mode in {"mv", "play"} and platform_workflows.event_live_button(session, frame):
                return "LIVE_EVENT_READY", None
            if mode == "rewards" and reward_workflow.is_rewards_page(session, frame):
                return "REWARDS_READY", None
            if mode == "exchange" and (
                exchange_workflow.is_exchange_page(session, frame) or exchange_workflow.is_exchange_receipt(session, frame)
            ):
                return "EXCHANGE_READY", None
            is_loading, _ = flows.detect_loading_frame(
                frame, **loading, template=loading_template["file"],
                template_threshold=loading_template["threshold"],
                template_roi=tuple(loading_template["roi"]),
            )
            if not is_loading:
                if marker(frame):
                    return "HOME", None
                if is_mobile_title(session, frame):
                    return "TITLE", TITLE_BUTTON_CENTER
                result = session.context.run_recognition_direct(JRecognitionType.TemplateMatch, params, frame)
                if result and result.hit and result.box:
                    box = result.box
                    return "TITLE", (box.x + box.w // 2, box.y + box.h // 2)
                if mode != "title" and recovery_clicks < 8:
                    recovered = recover_task_entry(session, frame)
                    if recovered:
                        recovery_clicks += 1
                        flows.log(f"任务入口 · 退出{recovered}，重新确认当前界面")
        time.sleep(cfg["flow"]["rate_limit_ms"] / 1000)

    if last_shape and not session.frame_valid:
        flows.log(f"未获得有效横屏画面，当前截图维度为 {last_shape}。", "WARN")
    return "TITLE_NOT_FOUND", None


def login(session, cfg, marker, *, mode):
    title_only = mode == "title"
    settings = cfg["flow"]
    button_visible = flows.make_button_visible_fn(session, cfg)
    deadline = time.monotonic() + settings["overall_timeout_sec"]
    clicks = 0
    restarted_dark_screen = False
    reason = "TITLE_NOT_FOUND"

    for attempt in range(settings["max_restarts"] + 1):
        if session.tasker.stopping or time.monotonic() >= deadline:
            break
        if attempt:
            time.sleep(settings["restart_wait_sec"])
            if session.tasker.stopping:
                break
        if not session.launch():
            reason = "LAUNCH_FAILED"
            continue

        while time.monotonic() < deadline and not session.tasker.stopping:
            state, position = wait_for_entry(session, cfg, marker, deadline=deadline, mode=mode)
            if state in READY_STATES:
                return True, state
            if state == "HOME" and title_only:
                return True, "ALREADY_IN_GAME"
            if state == "HOME" or (state == "TITLE" and title_only):
                return True, state
            if state == "DARK_STARTUP" and not restarted_dark_screen and attempt < settings["max_restarts"]:
                if session.tasker.stopping:
                    return False, "CANCELLED"
                if not session.stop_game():
                    return False, "DARK_STARTUP_STOP_FAILED"
                restarted_dark_screen = True
                flows.log("启动 · 游戏持续黑屏，已关闭并准备重新启动", "WARN")
            if state != "TITLE":
                reason = state
                break
            if clicks >= settings["max_clicks"]:
                return False, "LOGIN_CLICK_LIMIT"
            if not session.alive():
                reason = "GAME_PROCESS_DIED"
                break

            clicks += 1
            if not session.post_click(*position).wait().succeeded:
                return False, "LOGIN_CLICK_FAILED"
            verdict, detail = flows.post_click_verify(
                cfg, screencap_fn=session.capture, is_alive_fn=session.alive,
                button_visible_fn=lambda frame: is_mobile_title(session, frame) or button_visible(frame),
                marker_hit_fn=marker,
                probe_fn=flows.save_probe_frame, log_fn=flows.log,
                click_fn=lambda x, y: session.post_click(x, y).wait(),
            )
            flows.log(f"登录判定 {verdict} · {detail}")
            if verdict == "MARKER":
                return True, verdict
            if verdict in {"LEFT_TITLE", "TIMEOUT"}:
                flows.log("登录 · 等待签到及加载结束，复查主界面")
                state, _ = wait_for_entry(session, cfg, marker, deadline=deadline, mode=mode, after_title=True)
                if state == "HOME":
                    return True, "MARKER"
                if state in READY_STATES:
                    return True, state
                if state == "TITLE":
                    continue
                return False, "CANCELLED" if session.tasker.stopping else "LOGIN_UNVERIFIED"
            reason = verdict
            if verdict == "SESSION_LOST":
                break

    return False, "CANCELLED" if session.tasker.stopping else reason


def run_task(context, mode):
    options = None
    if mode == "play":
        options = read_play_options(context)
    elif mode == "produce":
        options = read_produce_options(context)
    cfg = flows.load_settings()
    if "popup_clear" in cfg["flow"]:
        cfg["flow"]["popup_clear"]["enabled"] = False
    for name in AUTOMATIC_FLOWS:
        cfg["flow"][f"{name}_enabled"] = mode == name
    cfg["flow"]["mv_explore"] = mode == "explore"

    session = AndroidSession(context, guard_popups=True)
    home_marker = flows.make_marker_hit_fn(session, cfg)
    if home_marker is None:
        return False, "MISSING_HOME_TEMPLATES"

    def marker(frame):
        return bool(
            locate(session, frame, produce_workflow.MENU)
            and locate(session, frame, platform_workflows.HOME_LIVE)
            and home_marker(docked(session, frame, "rt"))
        )

    ok, reason = login(session, cfg, marker, mode=mode)
    if not ok:
        return ok, reason
    if mode == "produce":
        resume = reason == "PRODUCE_RESUME"
        if resume:
            flows.log("育成 · 继续当前轮次")

        def reconnect_produce():
            connected, state = login(session, cfg, marker, mode="produce")
            return connected and state in {"HOME", "MARKER", "PRODUCE_HUB"}

        return produce_workflow.run_produce(cfg, session, marker, options, resume=resume, reconnect=reconnect_produce)
    if reason == "PLAY_RESUME":
        flows.log("跳过打歌 · 继续本轮结算")
        return platform_workflows.finish_play(session, marker)

    if mode == "explore":
        session.guard_popups = False
        result = flows.mv_explore_loop(
            cfg, screencap_fn=session.capture, is_alive_fn=session.alive,
            save_fn=flows.save_probe_frame, log_fn=flows.log,
        )
        return bool(result.get("saved")), f"MV_CAPTURE {result.get('stop_reason')} saved={result.get('saved')}"
    if mode == "rewards":
        return reward_workflow.run_rewards(session, marker)
    if mode == "exchange":
        return exchange_workflow.run_exchange(session, marker)
    if mode in AUTOMATIC_FLOWS:
        workflow = AUTOMATIC_FLOWS[mode]
        ok, reason = workflow(cfg, session, marker, options) if options is not None else workflow(cfg, session, marker)
        if reason == "MV_RETURN_RELOGIN":
            logged_in, state = login(session, cfg, marker, mode="login")
            return (True, "MV_COMPLETE_AFTER_RELOGIN") if logged_in else (False, state)
        return ok, reason
    return True, reason


_revision_file = Path(__file__).with_name(".resource-version")
RESOURCE_REVISION = _revision_file.read_text().strip() if _revision_file.is_file() else "bundled"


def write_result(mode, ok, reason, elapsed):
    flows.DEBUG_DIR.mkdir(parents=True, exist_ok=True)
    result = {"task": mode, "ok": ok, "reason": reason, "time": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
    result.update(resource_revision=RESOURCE_REVISION, elapsed_sec=round(elapsed, 2))
    if mode == "produce":
        result.update(
            stop_reason=flows._LAST_PRODUCE_STOP_REASON,
            st_reading=flows._LAST_PRODUCE_ST_READING,
            diagnostics=flows._LAST_PRODUCE_DIAG,
        )
    temp = flows.DEBUG_DIR / "last_result.tmp"
    temp.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temp.replace(flows.DEBUG_DIR / "last_result.json")


class RunScsp(CustomAction):
    def run(self, context, argv):
        mode = None
        started = time.monotonic()
        try:
            mode = json.loads(argv.custom_action_param)["mode"]
            if mode not in {"login", "title", "explore", "rewards", "exchange", *AUTOMATIC_FLOWS}:
                raise ValueError(f"Unknown SCSP task: {mode!r}")
            flows.log(f"开始安卓任务 {mode} · 资源 {RESOURCE_REVISION}")
            flows._LAST_PRODUCE_STOP_REASON = ""
            flows._LAST_PRODUCE_ST_READING = ""
            flows._LAST_PRODUCE_DIAG.clear()
            ok, result = run_task(context, mode)
        except Exception as exc:
            flows.log(traceback.format_exc(), "ERROR")
            ok, result = False, str(exc)
        try:
            elapsed = time.monotonic() - started
            write_result(mode, ok, result, elapsed)
            flows.log(f"安卓任务 {mode} 结束 · {result} · 耗时 {elapsed:.1f}s", "OK" if ok else "WARN")
            if not ok and not context.tasker.stopping:
                flows.save_probe_frame(AndroidSession(context).capture(), f"{mode}_final")
        except Exception:
            flows.log(traceback.format_exc(), "ERROR")
        return ok


def main():
    if len(sys.argv) != 2:
        raise SystemExit("Missing MaaFwApp agent identifier")
    Library.open(Path(os.environ["MAAFW_BINARY_PATH"]), agent_server=True)
    if not AgentServer.register_custom_action("ScspRun", RunScsp()):
        raise SystemExit("Could not register ScspRun")
    if not AgentServer.start_up(sys.argv[1]):
        raise SystemExit("Could not start SCSP agent")
    try:
        AgentServer.join()
    finally:
        AgentServer.shut_down()


if __name__ == "__main__":
    main()
