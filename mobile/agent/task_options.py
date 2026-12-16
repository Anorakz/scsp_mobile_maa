"""Read the task's Project Interface overrides without sharing state between runs."""

import re
from dataclasses import dataclass


@dataclass(frozen=True)
class RecoveryOption:
    # 0 preserves the single-potion fallback. "full" uses the natural cap.
    target: int | str = 0

    @property
    def top_up(self):
        return self.target if self.target != "off" else 0

    @property
    def fallback(self):
        return self.target == 0


@dataclass(frozen=True)
class PlayOptions:
    song: str = ""
    unit: int = 0
    recovery: RecoveryOption = RecoveryOption()
    max_cost: bool = False
    rounds: int = 1


@dataclass(frozen=True)
class ProduceOptions:
    group: str = "current"
    episode: int = 2
    unit: int = 0
    recovery: RecoveryOption = RecoveryOption()
    max_cost: bool = False


GROUPS = {
    "current": "当前组合",
    "illumination": "illumination STARS",
    "antica": "L’Antica",
    "houkago": "放課後クライマックスガールズ",
    "alstroemeria": "ALSTROEMERIA",
    "straylight": "Straylight",
    "noctchill": "noctchill",
    "shhis": "SHHis",
    "cometik": "CoMETIK",
}


def value(context, node, default):
    data = context.get_node_data(node) or {}
    return data.get("attach", {}).get("value", default)


def number(raw, low, high, label):
    if not re.fullmatch(r"[0-9]{1,4}", str(raw)):
        raise ValueError(f"{label}需要整数")
    result = int(raw)
    if not low <= result <= high:
        raise ValueError(f"{label}需要介于 {low} 和 {high} 之间")
    return result


def read_recovery(context, node):
    raw = value(context, node, "0")
    return RecoveryOption(raw if raw in ("off", "full") else number(raw, 0, 1000, "补给目标"))


def read_max_cost(context, node):
    return bool(number(value(context, node, 0), 0, 1, "最大消耗开关"))


def read_play_options(context):
    song = str(value(context, "ScspPlaySong", "")).strip()
    if len(song) > 100 or any(ord(ch) < 32 for ch in song):
        raise ValueError("曲名需要在一行内输入，最多 100 个字符")
    unit = number(value(context, "ScspPlayUnit", 0), 0, 20, "打歌编队")
    return PlayOptions(
        song, unit, read_recovery(context, "ScspPlayRecovery"), read_max_cost(context, "ScspPlayMaxCost"),
        number(value(context, "ScspPlayRounds", 1), 1, 20, "连续打歌次数"),
    )


def read_produce_options(context):
    group = value(context, "ScspProduceGroup", "current")
    if group not in GROUPS:
        raise ValueError("育成组合无效")
    episode = number(value(context, "ScspProduceEpisode", 2), 1, 3, "剧本")
    unit = number(value(context, "ScspProduceUnit", 0), 0, 3, "育成编队")
    return ProduceOptions(
        group, episode, unit, read_recovery(context, "ScspProduceRecovery"),
        read_max_cost(context, "ScspProduceMaxCost"),
    )
