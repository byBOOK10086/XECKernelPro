"""第二 UI 界面层设计稿 v2 —— 按项目真实功能盘点重做。

只出图，不改任何产品代码。

盘点来源（manager/app/src/main/java/me/weishu/kernelsu）：
  ui/navigation3/Routes.kt        27 条路由
  ui/screen/                       22 个页面目录
  ui/screen/home/HomeMiuix.kt      首页：告警区 / 状态卡 / 设备 / 安全 / 概况 / 支持
  ui/screen/tools/ToolsScreen.kt   工具箱：评分卡 + 5 项工具 + 指纹自检
  ui/screen/detect/DetectMiuix.kt  检测页：XEC SCORE 9 项
  ui/screen/settings/SettingsMiuix.kt  设置：12 组

画布 392x844 @3x。
"""
from functools import lru_cache
from math import cos, sin, tau
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'artifacts'
SCALE = 3
W, H = 392, 844

# ---- 令牌：浅色档 ----
BG = '#F7F8F6'
PAPER = '#FFFFFF'
MUTED = '#F2F5F1'
INK = '#29332E'
SECONDARY = '#4E5A52'
MUTED_INK = '#8A9690'
DIVIDER = '#E9EDE9'
ACCENT = '#FF9402'
SOFT = '#FFE9D8'
ACCENT_INK = '#A04800'
SUCCESS = '#3F7F5F'
SUCCESS_TINT = '#EAF1EB'
SUCCESS_PILL = '#DCEADF'
DANGER = '#C2453A'
DANGER_TINT = '#FBECEA'
# 这一层不用黄色：告警直接落到品牌橙上（与 SukiTokens.kt 保持一致）。
WARN = ACCENT
WARN_TINT = SOFT
NAV_BG = '#EEF0EC'
BRAND_BLUE = '#4166BF'


def hexrgb(value):
    value = value.lstrip('#')
    return tuple(int(value[i:i + 2], 16) for i in (0, 2, 4))


def on_fill(value):
    """深色块上用白字，浅色块上用 INK。"""
    r, g, b = hexrgb(value)
    return '#FFFFFF' if (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255 < 0.55 else INK


class Canvas:
    def __init__(self, w=W, h=H):
        self.w, self.h = w, h
        self.im = Image.new('RGB', (w * SCALE, h * SCALE), BG)
        self.d = ImageDraw.Draw(self.im)

    @staticmethod
    @lru_cache(None)
    def _font(size, bold):
        name = 'msyhbd.ttc' if bold else 'msyh.ttc'
        return ImageFont.truetype(str(Path('C:/Windows/Fonts') / name), size * SCALE)

    def text(self, x, y, value, size, color=INK, bold=False, align='left'):
        face = self._font(size, bold)
        left, top, right, bottom = face.getbbox(value)
        width = right - left
        offset = {'left': 0, 'center': width / 2, 'right': width}[align]
        self.d.text((x * SCALE - offset - left, y * SCALE - (top + bottom) / 2),
                    value, fill=color, font=face)
        return width / SCALE

    def box(self, x0, y0, x1, y1, radius, fill=None, outline=None, width=1):
        self.d.rounded_rectangle(
            (round(x0 * SCALE), round(y0 * SCALE), round(x1 * SCALE), round(y1 * SCALE)),
            round(radius * SCALE), fill=fill, outline=outline, width=round(width * SCALE))

    def line(self, points, color, width=1):
        self.d.line([(round(x * SCALE), round(y * SCALE)) for x, y in points],
                    fill=color, width=round(width * SCALE), joint='curve')

    def circle(self, x, y, r, fill=None, outline=None, width=1):
        self.d.ellipse((round((x - r) * SCALE), round((y - r) * SCALE),
                        round((x + r) * SCALE), round((y + r) * SCALE)),
                       fill=fill, outline=outline, width=round(width * SCALE))

    def arc(self, x, y, r, a0, a1, color, width=1.6):
        self.d.arc((round((x - r) * SCALE), round((y - r) * SCALE),
                    round((x + r) * SCALE), round((y + r) * SCALE)),
                   a0, a1, fill=color, width=round(width * SCALE))

    def dashed_box(self, x0, y0, x1, y1, radius, color, width=1.6, dash=6, gap=5):
        """虚线圆角矩形：SukiSU 用它标记可操作的空态。"""
        import math
        r = radius
        pts = []

        def arc(cx, cy, a0, a1):
            for i in range(25):
                a = math.radians(a0 + (a1 - a0) * i / 24)
                pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))

        arc(x1 - r, y0 + r, -90, 0)
        arc(x1 - r, y1 - r, 0, 90)
        arc(x0 + r, y1 - r, 90, 180)
        arc(x0 + r, y0 + r, 180, 270)
        pts.append(pts[0])
        acc, drawing = 0.0, True
        for i in range(len(pts) - 1):
            (ax, ay), (bx, by) = pts[i], pts[i + 1]
            length = math.hypot(bx - ax, by - ay)
            pos = 0.0
            while pos < length:
                need = (dash if drawing else gap) - acc
                step = min(need, length - pos)
                if drawing:
                    self.line([(ax + (bx - ax) * pos / length, ay + (by - ay) * pos / length),
                               (ax + (bx - ax) * (pos + step) / length,
                                ay + (by - ay) * (pos + step) / length)], color, width)
                pos += step
                acc += step
                if acc >= (dash if drawing else gap):
                    acc, drawing = 0.0, not drawing

    # ---- 图标 ----
    def icon(self, name, x, y, color, weight=1.8):
        def stroke(points, w=weight):
            self.line([(x + a, y + b) for a, b in points], color, w)

        if name == 'device':
            stroke([(-10, 0), (0, -9), (10, 0)])
            stroke([(-7, -2), (-7, 8), (-2, 8), (-2, 3), (2, 3), (2, 8), (7, 8), (7, -2)])
        elif name == 'access':
            stroke([(0, -9), (8, -6), (8, 1), (6, 5), (0, 9), (-6, 5), (-8, 1), (-8, -6), (0, -9)])
        elif name == 'modules':
            stroke([(-8, -6), (-3, -6), (-3, -9), (3, -9), (3, -6), (7, -6), (7, -2), (10, -2),
                    (10, 3), (7, 3), (7, 8), (2, 8), (2, 5), (-3, 5), (-3, 8), (-8, 8), (-8, -6)])
        elif name == 'settings':
            outline = []
            for index in range(32):
                angle = index * tau / 32
                radius = 9.5 if index % 4 in (0, 1) else 7.3
                outline.append((radius * cos(angle), radius * sin(angle)))
            stroke(outline + outline[:1])
            self.circle(x, y, 3, outline=color, width=weight)
        elif name == 'search':
            self.circle(x - 2, y - 2, 6.5, outline=color, width=weight)
            stroke([(3, 3), (8, 8)])
        elif name == 'power':
            self.arc(x, y, 7.5, 300, 600, color, weight)
            stroke([(0, -9), (0, -1)])
        elif name == 'refresh':
            self.arc(x, y, 7.5, 40, 340, color, weight)
            stroke([(6, -4), (6.5, 0.5), (2, 0.5)])
        elif name == 'chevron':
            stroke([(-3, -6), (3, 0), (-3, 6)])
        elif name == 'back':
            stroke([(3, -6), (-3, 0), (3, 6)])
        elif name == 'palette':
            self.circle(x, y, 9, outline=color, width=weight)
            for dx, dy in ((-4, -2), (0, -5), (4, -2)):
                self.circle(x + dx, y + dy, 1.4, fill=color)
        elif name == 'canvas':
            stroke([(-9, -6), (9, -6), (9, 6), (-9, 6), (-9, -6)])
            stroke([(-9, -1), (9, -1)])
            stroke([(-2, -1), (-2, 6)])
        elif name == 'font':
            stroke([(-7, -7), (7, -7)])
            stroke([(0, -7), (0, 8)])
            stroke([(-4, 8), (4, 8)])
        elif name == 'shield':
            stroke([(0, -9), (8, -6), (8, 1), (6, 5), (0, 9), (-6, 5), (-8, 1), (-8, -6), (0, -9)])
            stroke([(-3, 0), (-1, 3), (4, -3)])
        elif name == 'list':
            for dy in (-6, 0, 6):
                stroke([(-8, dy), (8, dy)])
        elif name == 'info':
            self.circle(x, y, 9, outline=color, width=weight)
            stroke([(0, -3), (0, 4)])
            self.circle(x, y - 5.5, 1.2, fill=color)
        elif name == 'update':
            stroke([(0, 8), (0, -6)])
            stroke([(-5, -1), (0, -7), (5, -1)])
            stroke([(-8, 9), (8, 9)])
        elif name == 'key':
            self.circle(x - 4, y, 4.5, outline=color, width=weight)
            stroke([(0.5, 0), (9, 0)])
            stroke([(6, 0), (6, 4)])
        elif name == 'apps':
            for dx in (-6, 0, 6):
                for dy in (-6, 0, 6):
                    self.circle(x + dx, y + dy, 2, fill=color)
        elif name == 'eye_off':
            self.arc(x, y + 3, 9, 200, 340, color, weight)
            stroke([(-9, 0), (9, 0)])
            stroke([(-7, -7), (7, 7)])
        elif name == 'finger':
            self.arc(x, y, 9, 180, 360, color, weight)
            self.arc(x, y, 5, 180, 360, color, weight)
            stroke([(-9, 0), (-9, 6)])
            stroke([(9, 0), (9, 6)])
            stroke([(0, -9), (0, 6)])
        elif name == 'store':
            stroke([(-9, -5), (9, -5), (8, 8), (-8, 8), (-9, -5)])
            stroke([(-4, -5), (-4, -8), (4, -8), (4, -5)])
        elif name == 'wallpaper':
            stroke([(-9, -7), (9, -7), (9, 7), (-9, 7), (-9, -7)])
            self.circle(x - 3, y - 2, 2, fill=color)
            stroke([(-9, 5), (-2, -1), (3, 3), (6, 0), (9, 4)])
        elif name == 'cloud':
            self.arc(x - 3, y, 5, 90, 270, color, weight)
            self.arc(x + 3, y - 2, 6, 180, 360, color, weight)
            stroke([(-3, 5), (6, 5)])
        elif name == 'template':
            stroke([(-8, -8), (8, -8), (8, 8), (-8, 8), (-8, -8)])
            stroke([(-4, -3), (4, -3)])
            stroke([(-4, 2), (1, 2)])
        elif name == 'unmount':
            stroke([(-8, -6), (8, -6)])
            stroke([(0, -6), (0, 6)])
            stroke([(-5, 2), (0, 7), (5, 2)])
        elif name == 'log':
            stroke([(-8, -8), (8, -8), (8, 8), (-8, 8), (-8, -8)])
            for dy in (-4, 0, 4):
                stroke([(-4, dy), (4, dy)])
        elif name == 'adb':
            stroke([(-6, -8), (6, -8), (6, 4), (-6, 4), (-6, -8)])
            stroke([(-3, 8), (3, 8)])
            stroke([(0, 4), (0, 8)])
        elif name == 'partition':
            stroke([(-9, -7), (9, -7)])
            stroke([(-9, 0), (9, 0)])
            stroke([(-9, 7), (9, 7)])
        elif name == 'restart':
            self.arc(x, y, 8, 30, 330, color, weight)
            stroke([(5, -6), (7, -1), (2, -2)])
        elif name == 'bug':
            self.circle(x, y, 6, outline=color, width=weight)
            stroke([(-9, -3), (-6, -1)])
            stroke([(9, -3), (6, -1)])
            stroke([(-9, 3), (-6, 1)])
            stroke([(9, 3), (6, 1)])
        elif name == 'trash':
            stroke([(-7, -6), (7, -6)])
            stroke([(-5, -6), (-5, 8), (5, 8), (5, -6)])
            stroke([(-2, -9), (2, -9)])
        elif name == 'lock':
            stroke([(-6, -1), (6, -1), (6, 8), (-6, 8), (-6, -1)])
            self.arc(x, y - 3, 4, 180, 360, color, weight)
        elif name == 'tools':
            stroke([(-8, 8), (2, -2)])
            stroke([(2, -2), (5, -5), (8, -2), (5, 1), (2, -2)])
            stroke([(-8, -8), (-3, -3)])

    # ---- 复用组件 ----
    def status_bar(self):
        self.text(22, 24, '9:41', 12, bold=True)
        for index, height in enumerate((3, 5, 7, 9)):
            self.box(324 + index * 3, 28 - height, 326 + index * 3, 28, 1, SECONDARY)
        for radius in (7, 4):
            self.arc(344, 28, radius, 225, 315, SECONDARY, 1.2)
        self.box(343, 26, 345, 28, 1, SECONDARY)
        self.box(356, 20, 370, 28, 2, SECONDARY)
        self.box(371, 22, 372, 26, 1, SECONDARY)

    def brand_bar(self, actions=True):
        logo = Image.open(ROOT / 'manager/app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp').convert('RGBA')
        logo.thumbnail((50 * SCALE, 50 * SCALE), Image.Resampling.LANCZOS)
        self.im.paste(logo, (17 * SCALE, 62 * SCALE), logo)
        width = self.text(76, 89, 'XECKernel', 27, bold=True)
        self.text(76 + width + 1, 89, 'Ultra', 24, BRAND_BLUE, True)
        if actions:
            self.icon('power', 325, 89, SECONDARY)
            self.icon('refresh', 354, 89, SECONDARY)

    def sub_bar(self, title):
        """二级页顶栏：返回 + 标题。"""
        self.icon('back', 30, 89, SECONDARY, 2)
        self.text(48, 89, title, 17, INK, True)

    def page_title(self, title, subtitle=None, y=132):
        self.text(22, y, title, 28, bold=True)
        if subtitle:
            self.text(24, y + 30, subtitle, 12, MUTED_INK)

    def section(self, y, value, x=23):
        self.text(x, y, value, 13, SECONDARY, True)

    def nav(self, active):
        self.box(24, 751, 368, 813, 31, NAV_BG)
        slots = (('device', '设备', 67), ('access', '超级用户', 151),
                 ('modules', '模块', 235), ('settings', '设置', 319))
        if active:
            x = dict((n, c) for n, _, c in slots)[active]
            self.box(x - 39, 757, x + 39, 807, 25, SOFT)
        for name, label, x in slots:
            color = ACCENT_INK if name == active else SECONDARY
            self.icon(name, x, 775, color)
            self.text(x, 795, label, 9, color, name == active, 'center')
        self.box(146, 830, 246, 834, 2, INK)

    def card(self, y0, y1, radius=20, bg=PAPER, x0=20, x1=372):
        self.box(x0, y0, x1, y1, radius, bg)

    def item(self, y, title, value=None, icon_name=None, trailing='chevron',
             subtitle=None, height=44, divider=True, tint=None):
        """分组卡内的一行：只画内容与分割线。"""
        if divider:
            self.line([(39, y), (353, y)], DIVIDER)
        left = 39
        if icon_name:
            self.icon(icon_name, 54, y + height / 2, tint or ACCENT_INK)
            left = 76
        ty = y + height / 2 - (7 if subtitle else 0)
        self.text(left, ty, title, 13, INK)
        if subtitle:
            self.text(left, y + height / 2 + 9, subtitle, 10, MUTED_INK)
        if value:
            # 有开关时把文字让到开关左边，否则会被开关盖住。
            right = 306 if trailing.startswith('toggle') else 338
            self.text(right, y + height / 2, value, 11, SECONDARY, align='right')
        if trailing == 'chevron':
            self.icon('chevron', 352, y + height / 2, MUTED_INK, 1.6)
        elif trailing == 'toggle_on':
            self.box(318, y + height / 2 - 11, 352, y + height / 2 + 11, 11, ACCENT)
            self.circle(341, y + height / 2, 8, fill=PAPER)
        elif trailing == 'toggle_off':
            self.box(318, y + height / 2 - 11, 352, y + height / 2 + 11, 11, '#D8DDD9')
            self.circle(329, y + height / 2, 8, fill=PAPER)
        elif trailing == 'dot':
            self.circle(346, y + height / 2, 4, fill=SUCCESS)
        elif trailing == 'dot_off':
            self.circle(346, y + height / 2, 4, fill='#C9D0CB')

    def tag(self, x, y, value, fg=SUCCESS, bg=SUCCESS_PILL, size=10, pad=10):
        width = self.text(0, -999, value, size, fg, True) + pad * 2
        self.box(x, y - 10, x + width, y + 10, 10, bg)
        self.text(x + pad, y, value, size, fg, True)
        return width

    def app_icon(self, x, y, size, tint, glyph):
        self.box(x, y, x + size, y + size, size * 0.28, tint)
        self.text(x + size / 2, y + size / 2, glyph, size * 0.36, ACCENT_INK, True, 'center')

    def save(self, name):
        path = OUT / name
        self.im.save(path, optimize=True)
        return path


# =====================================================================
# 01 设备（首页）—— 状态卡 + 设备 + 安全
# =====================================================================
def draw_home():
    c = Canvas()
    c.status_bar()
    c.brand_bar()

    # 状态卡
    c.box(20, 130, 372, 333, 25, SUCCESS_TINT)
    c.tag(42, 164, 'LKM')
    c.text(42, 201, '内核正常运行', 26, bold=True)
    c.text(43, 235, 'ROOT 已就绪', 12, SUCCESS, True)
    c.line([(31, 260), (361, 260)], '#D5E0D7')
    for center, value, label in ((82, '6.1.75', '内核'), (196, '31461', '管理器'), (309, '8', '超级用户')):
        c.text(center, 284, value, 18, bold=True, align='center')
        c.text(center, 311, label, 11, SECONDARY, align='center')
    for x in (139, 253):
        c.line([(x, 271), (x, 320)], '#D5E0D7')

    # 设备：内核版本 / TEE 引擎 / 设备型号（DeviceSection）
    c.section(365, '设备')
    c.card(381, 513)
    c.item(381, '内核版本', '6.1.75', 'device', divider=False)
    c.item(425, 'TEE 引擎', 'TEE simulator', 'key')
    c.item(469, '设备型号', '本机型号', 'wallpaper', divider=False)

    # 安全：SELinux / SUSFS / Seccomp / 启动状态（SecurityPanel）
    c.section(545, '安全')
    c.card(561, 737)
    c.item(561, 'SELinux', '强制执行', 'shield', trailing='dot', divider=False)
    c.item(605, 'SUSFS', 'v2.3.0 已启用', 'modules', trailing='dot')
    c.item(649, 'Seccomp', '已启用', 'lock', trailing='dot')
    c.item(693, '启动状态', '稳定', 'power', trailing='dot', divider=False)

    c.nav('device')
    return c.save('sukisu-layer-01-home.png')


# =====================================================================
# 01b 设备（下滑）—— 概况 + 支持
# =====================================================================
def draw_home_more():
    c = Canvas()
    c.status_bar()
    c.brand_bar()

    c.section(132, '概况')
    c.card(148, 236)
    c.item(148, '超级用户', '8 个应用', 'access', divider=False)
    c.item(192, '授权记录', '查看明细', 'log', divider=False)

    c.section(268, '支持')
    c.card(284, 372)
    c.item(284, '开发者列表', '', 'user', divider=False)
    c.item(328, '了解 KernelSU', '', 'info', divider=False)

    c.section(404, '提示')
    c.box(20, 420, 372, 500, 20, WARN_TINT)
    c.text(40, 446, '检测到 2 项风险', 13, WARN, True)
    c.text(40, 470, '打开工具箱查看评分明细', 11, SECONDARY)
    c.icon('chevron', 352, 460, WARN, 1.6)

    c.nav('device')
    return c.save('sukisu-layer-01b-home-more.png')


# =====================================================================
# 02 超级用户
# =====================================================================
def draw_superuser():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('超级用户', '8 个应用已获得授权')

    c.box(20, 196, 372, 240, 22, MUTED)
    c.icon('search', 44, 218, MUTED_INK)
    c.text(62, 218, '搜索应用或包名', 13, MUTED_INK)

    apps = [
        ('MT 管理器', 'bin.mt.plus', 'M', True),
        ('Scene', 'com.omarea.vtools', 'S', True),
        ('Shizuku', 'moe.shizuku.privileged.api', 'S', True),
        ('终端', 'com.termux', 'T', True),
        ('浏览器', 'com.android.chrome', 'B', False),
    ]
    y = 258
    for name, pkg, glyph, granted in apps:
        c.box(20, y, 372, y + 68, 20, PAPER)
        c.app_icon(34, y + 12, 44, SOFT if granted else MUTED, glyph)
        c.text(92, y + 26, name, 13, INK, True)
        c.text(92, y + 46, pkg, 10, MUTED_INK)
        if granted:
            c.circle(334, y + 34, 4, fill=SUCCESS)
            c.text(318, y + 34, '已授权', 10, SUCCESS, True, 'right')
        else:
            c.text(318, y + 34, '未授权', 10, MUTED_INK, False, 'right')
        y += 76

    c.nav('access')
    return c.save('sukisu-layer-02-superuser.png')


# =====================================================================
# 03 模块
# =====================================================================
def draw_module():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('模块', '6 个启用 · 共 8 个')

    for index, (label, value) in enumerate((('全部', '8'), ('已启用', '6'), ('有更新', '1'))):
        x = 20 + index * 119
        c.box(x, 196, x + 114, 286, 20, PAPER)
        c.text(x + 18, 226, value, 26, INK, True)
        c.text(x + 18, 262, label, 11, SECONDARY)

    modules = [
        ('Tricky Store', 'v1.4.5', '密钥证明伪装', True),
        ('HMA-OSS', 'oss-177', '隐藏应用列表', True),
        ('ReZygisk', 'v1.0.0', 'Zygisk 实现', True),
        ('SUSFS 模块', 'v2.3.0', '内核补丁', False),
    ]
    y = 304
    for name, version, desc, enabled in modules:
        c.box(20, y, 372, y + 84, 20, PAPER)
        c.app_icon(34, y + 16, 44, SOFT if enabled else MUTED, name[0])
        c.text(92, y + 26, name, 13, INK, True)
        c.text(92, y + 46, desc, 10, MUTED_INK)
        c.text(92, y + 64, version, 10, SECONDARY)
        if enabled:
            c.box(318, y + 31, 352, y + 53, 11, ACCENT)
            c.circle(341, y + 42, 8, fill=PAPER)
        else:
            c.box(318, y + 31, 352, y + 53, 11, '#D8DDD9')
            c.circle(329, y + 42, 8, fill=PAPER)
        y += 92

    c.nav('modules')
    return c.save('sukisu-layer-03-module.png')


# =====================================================================
# 04 设置（一）—— 更新 / 外观 / 入口
# =====================================================================
def draw_settings():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('设置')

    c.section(196, '更新')
    c.card(212, 300)
    c.item(212, '检查更新', 'v31461', 'update', divider=False)
    c.item(256, '模块检查更新', '已开启', 'refresh', divider=False)

    c.section(332, '外观')
    c.card(348, 480)
    c.item(348, '主题', '跟随系统', 'palette', divider=False)
    c.item(392, '主题商店', '', 'store')
    c.item(436, '壁纸', '默认', 'wallpaper', divider=False)

    c.section(512, '功能入口')
    c.card(528, 660)
    c.item(528, '工具箱', '密钥 / 隐身 / 指纹', 'tools', divider=False)
    c.item(572, '远程助手', '', 'cloud')
    c.item(616, '应用配置模板', '', 'template', divider=False)

    c.nav('settings')
    return c.save('sukisu-layer-04-settings.png')


# =====================================================================
# 04b 设置（二）—— 超级用户 / 内核 / 防护
# =====================================================================
def draw_settings_more():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('设置')

    c.section(196, '超级用户')
    c.card(212, 300)
    c.item(212, 'su 兼容模式', '默认启用', 'access', divider=False)
    c.item(256, 'SELinux 隐藏', '已开启', 'eye_off', trailing='toggle_on', divider=False)

    c.section(332, '内核')
    c.card(348, 480)
    c.item(348, '内核卸载', '已支持', 'unmount', divider=False)
    c.item(392, 'su 日志', '', 'log')
    c.item(436, 'adb root', '已关闭', 'adb', divider=False)

    c.section(512, '防护')
    c.card(528, 704)
    c.item(528, '分区保护', '已开启', 'partition', trailing='toggle_on', divider=False)
    c.item(572, '严格模式', '关闭', 'lock', trailing='toggle_off')
    c.item(616, 'SUSFS 管理器', 'v2.3.0', 'modules')
    c.item(660, 'TEE 引擎', '已启用', 'key', trailing='toggle_on', divider=False)

    c.nav('settings')
    return c.save('sukisu-layer-04b-settings-more.png')


# =====================================================================
# 04c 设置（三）—— 系统 / 界面 / 关于
# =====================================================================
def draw_settings_more2():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('设置')

    c.section(196, '系统')
    c.card(212, 344)
    c.item(212, '软重启', '', 'restart', divider=False)
    c.item(256, '默认卸载模块', '关闭', 'unmount', trailing='toggle_off')
    c.item(300, '自动越狱', '关闭', 'bug', trailing='toggle_off', divider=False)

    c.section(376, '界面')
    c.card(392, 480)
    c.item(392, '首页画布', '自定义', 'canvas', divider=False)
    c.item(436, '组件透明', '100%', 'palette', divider=False)

    c.section(512, '关于')
    c.card(528, 660)
    c.item(528, 'GhostLock 提权', '', 'lock', divider=False)
    c.item(572, 'Web 调试', '关闭', 'bug', trailing='toggle_off')
    c.item(616, '卸载', '', 'trash', divider=False)

    c.nav('settings')
    return c.save('sukisu-layer-04c-settings-more2.png')


# =====================================================================
# 05 工具箱
# =====================================================================
def draw_tools():
    c = Canvas()
    c.status_bar()
    c.brand_bar(actions=False)
    c.page_title('工具箱')

    # 评分卡：点进去是检测页（XecScoreCard → Route.Detect）
    c.box(20, 196, 372, 308, 22, SOFT)
    c.text(40, 220, 'XEC SCORE', 11, ACCENT_INK, True)
    c.text(40, 256, '68', 32, ACCENT_INK, True)
    c.text(80, 264, '/ 100', 12, SECONDARY)
    c.box(292, 234, 336, 274, 12, ACCENT)
    c.text(314, 254, 'B', 18, '#FFFFFF', True, 'center')
    c.text(40, 288, '9 项检测 · 2 项待处理', 11, SECONDARY)
    c.icon('chevron', 356, 254, ACCENT_INK, 2)

    c.section(340, '工具')
    c.card(356, 576)
    c.item(356, '厂商密钥', '', 'key', divider=False)
    c.item(400, '收集密钥池', '', 'key')
    c.item(444, 'HMA-OSS', '', 'apps')
    c.item(488, 'OMY WebUI', '', 'key')
    c.item(532, '隐身模式', '', 'eye_off', trailing='toggle_on', divider=False)

    c.section(608, '指纹（自检）')
    c.card(624, 712)
    c.item(624, '设备指纹', '查看 / 修复', 'finger', divider=False)
    c.item(668, '安全补丁级别', '2025-11-01', 'shield', divider=False)

    c.nav('settings')
    return c.save('sukisu-layer-05-tools.png')


# =====================================================================
# 06 检测页（二级页）
# =====================================================================
def draw_detect():
    c = Canvas()
    c.status_bar()
    c.sub_bar('检测')

    # 评分大卡
    c.box(20, 130, 372, 300, 25, SOFT)
    c.text(42, 160, 'XEC SCORE', 12, ACCENT_INK, True)
    c.text(42, 212, '68', 48, ACCENT_INK, True)
    c.text(104, 228, '/ 100', 14, SECONDARY)
    c.box(300, 176, 348, 216, 12, ACCENT)
    c.text(324, 196, 'B', 20, '#FFFFFF', True, 'center')
    c.text(42, 268, '9 项检测 · 2 项待处理', 12, SECONDARY)

    # 九项明细（XecScoreItemId）
    c.section(332, '检测项')
    checks = [
        ('ROOT', '内核已加载', True),
        ('SELinux', '强制执行', True),
        ('SUSFS', 'v2.3.0 已启用', True),
        ('TEE', '待处理', False),
        ('DAEMON', '守护进程在线', True),
        ('LKM', '已加载', True),
        ('COMPAT', '兼容模式', True),
        ('STABLE', '稳定', True),
        ('MODE', 'LKM 模式', True),
    ]
    c.card(348, 348 + 9 * 44)
    for index, (name, value, ok) in enumerate(checks):
        y = 348 + index * 44
        c.item(y, name, value, 'shield' if ok else 'bug',
               trailing='dot' if ok else 'dot_off',
               divider=index != 0, tint=None if ok else DANGER)

    return c.save('sukisu-layer-06-detect.png')


# =====================================================================
# 07 设计规范
# =====================================================================
def draw_tokens():
    W2, H2 = 760, 900
    c = Canvas(W2, H2)
    t = c.text

    t(40, 44, '第二 UI 层 · 设计规范', 24, bold=True)
    t(40, 74, 'SukiSU 信息架构 × XEC 品牌色 · 浅色档', 12, SECONDARY)

    t(40, 116, '颜色', 15, bold=True)
    swatches = [
        ('BG 页面底', BG), ('PAPER 卡片', PAPER), ('MUTED 内嵌', MUTED),
        ('INK 主文字', INK), ('SECONDARY 次文字', SECONDARY), ('DIVIDER 分割', DIVIDER),
        ('ACCENT 强调', ACCENT), ('SOFT 强调底', SOFT), ('ACCENT_INK', ACCENT_INK),
        ('SUCCESS', SUCCESS), ('SUCCESS_TINT', SUCCESS_TINT), ('DANGER', DANGER),
    ]
    for index, (name, value) in enumerate(swatches):
        col, row = index % 4, index // 4
        x, y = 40 + col * 175, 142 + row * 74
        c.box(x, y, x + 160, y + 52, 12, value, outline=DIVIDER, width=1)
        fg = on_fill(value)
        t(x + 10, y + 14, name, 10, fg, True)
        t(x + 10, y + 34, value.upper(), 10, fg)

    t(40, 380, '圆角', 15, bold=True)
    for index, (name, value) in enumerate((('xs', 8), ('sm', 12), ('md', 16),
                                            ('lg', 22), ('xl', 28), ('bar', 32))):
        x = 40 + index * 118
        c.box(x, 406, x + 100, 466, value, PAPER, outline=DIVIDER, width=1)
        t(x + 50, 482, f'{name} {value}dp', 10, SECONDARY, False, 'center')

    t(40, 522, '字阶', 15, bold=True)
    y = 548
    for name, size, sample in (('display', 28, '内核正常运行'), ('title', 22, '超级用户'),
                               ('subtitle', 16, 'ROOT 已就绪'), ('body', 13, '内核版本'),
                               ('caption', 10, 'bin.mt.plus')):
        t(40, y, name, 10, MUTED_INK)
        t(110, y, sample, size, INK, size >= 22)
        t(700, y, f'{size}sp', 10, MUTED_INK, False, 'right')
        y += max(size, 14) + 16

    t(40, 760, '间距', 15, bold=True)
    for index, (name, value) in enumerate((('页面边距', 20), ('卡片间距', 12),
                                           ('卡片内边距', 19), ('行高', 44))):
        x = 40 + index * 175
        c.box(x, 786, x + value, 806, 2, ACCENT)
        t(x, 818, f'{name} {value}dp', 10, SECONDARY)

    t(40, 852, '动效', 15, bold=True)
    t(110, 852, '按压 140ms · 收缩 0.97 · 入场 320ms 错峰 45ms · 推入 420ms / 返回 340ms · CubicBezier(0.2, 0, 0, 1)',
      11, SECONDARY)

    path = OUT / 'sukisu-layer-07-tokens.png'
    c.im.save(path, optimize=True)
    return path


# =====================================================================
# 总览
# =====================================================================
def draw_overview(paths, name, title, subtitle):
    gap, pad, head = 30, 36, 66
    shots = [Image.open(p) for p in paths]
    count = len(shots)
    sheet_w = (pad * 2 + W * count + gap * (count - 1)) * SCALE
    sheet_h = (pad * 2 + H + head) * SCALE
    sheet = Image.new('RGB', (sheet_w, sheet_h), '#E7E9E6')
    d = ImageDraw.Draw(sheet)
    face = ImageFont.truetype('C:/Windows/Fonts/msyhbd.ttc', 28 * SCALE)
    small = ImageFont.truetype('C:/Windows/Fonts/msyh.ttc', 18 * SCALE)
    d.text((pad * SCALE, pad * SCALE), title, fill=INK, font=face)
    d.text((pad * SCALE, (pad + 40) * SCALE), subtitle, fill=SECONDARY, font=small)
    for index, shot in enumerate(shots):
        sheet.paste(shot, ((pad + index * (W + gap)) * SCALE, (pad + head) * SCALE))
    path = OUT / name
    sheet.save(path, optimize=True)
    return path


if __name__ == '__main__':
    OUT.mkdir(parents=True, exist_ok=True)
    home = draw_home()
    home_more = draw_home_more()
    su = draw_superuser()
    mod = draw_module()
    s1 = draw_settings()
    s2 = draw_settings_more()
    s3 = draw_settings_more2()
    tools = draw_tools()
    detect = draw_detect()
    tokens = draw_tokens()

    made = [
        draw_overview([home, su, mod, s1], 'sukisu-layer-overview-a.png',
                      '第二 UI 界面层 · 主分页',
                      '设备 / 超级用户 / 模块 / 设置 · 392×844 @3x · 仅设计稿'),
        draw_overview([home_more, tools, detect, s2], 'sukisu-layer-overview-b.png',
                      '第二 UI 界面层 · 二级页与设置续页',
                      '设备下滑 / 工具箱 / 检测页 / 设置（二）'),
        draw_overview([s3], 'sukisu-layer-overview-c.png',
                      '第二 UI 界面层 · 设置（三）',
                      '系统 / 界面 / 关于'),
    ]
    for p in [home, home_more, su, mod, s1, s2, s3, tools, detect, tokens] + made:
        print(p.name, p.stat().st_size)
