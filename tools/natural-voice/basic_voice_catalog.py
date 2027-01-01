"""Authenticated desktop basic voice catalog.

New optional providers are registered on the PC, not in the Android APK.
Phone system TTS is intentionally absent: it is always provided by Android.
"""
from dataclasses import dataclass
import re


@dataclass(frozen=True)
class BasicProvider:
    id: str
    title: str
    subtitle: str
    description: str
    engine: object
    supports_three: bool = False
    timeout_ms: int = 12000
    source: str = "pc_basic"

    def __post_init__(self):
        if (not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,47}", self.id) or self.id in LEGACY or self.id == "phone"
                or not 0 < len(self.title) <= 48 or not 0 < len(self.subtitle) <= 96
                or not 0 < len(self.description) <= 240 or not 3000 <= self.timeout_ms <= 150000):
            raise ValueError("invalid desktop basic voice descriptor")
        if self.source not in ("pc_basic", "pc_breeze"):
            raise ValueError("invalid basic voice source")

    @property
    def available(self):
        return bool(self.engine.available)

    def row(self):
        return dict(id=self.id, title=self.title, subtitle=self.subtitle, description=self.description,
                    supportsThreeVoice=self.supports_three, timeoutMs=self.timeout_ms,
                    available=self.available, previewAvailable=self.available)


LEGACY = {
    "auto": ("自动", "随正文语言切换", "自动识别章节语言。中文、英文使用晓晓，日语优先七海。", True),
    "xiaoxiao": ("晓晓", "中文／英语 · 电脑本地", "固定使用晓晓，适合中文和英文。", True),
    "xiaoxiao_cloud": ("晓晓 (云端)", "中文／英语 · 需电脑配置 Azure", "使用电脑端配置的官方 Azure Speech API，需联网。", True),
    "nanami": ("七海", "日语 · 电脑本地", "固定使用七海，适合日语。", False),
}


def default_providers(breeze):
    return [BasicProvider("breeze", "鲸鲸", "中文优先 · 本地神经女声",
                          "本地鲸鲸。首次加载需要等待；目前基础单声运行，多人声设置保留，切回支持的电脑模型后恢复。",
                          breeze, timeout_ms=150000, source="pc_breeze")]


def catalog(available, providers):
    rows = [dict(id=id, title=title, subtitle=subtitle, description=description,
                 supportsThreeVoice=three, timeoutMs=12000, available=id in available,
                 previewAvailable=id in available)
            for id, (title, subtitle, description, three) in LEGACY.items()]
    rows.extend(p.row() for p in providers.values())
    return rows
