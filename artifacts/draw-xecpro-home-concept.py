from functools import lru_cache
from math import cos, sin, tau
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
SCALE = 3
WIDTH, HEIGHT = 392, 844
BG, PAPER, MUTED_PAPER = '#F7F8F6', '#FFFFFF', '#F2F5F1'
INK, SECONDARY, DIVIDER = '#29332E', '#4E5A52', '#E9EDE9'
ACCENT, SOFT, ACCENT_INK = '#FF9402', '#FFF3E6', '#874600'
SUCCESS = '#3F7F5F'
im = Image.new('RGB', (WIDTH * SCALE, HEIGHT * SCALE), BG)
draw = ImageDraw.Draw(im)


@lru_cache(None)
def font(size, bold):
    name = 'msyhbd.ttc' if bold else 'msyh.ttc'
    return ImageFont.truetype(str(Path('C:/Windows/Fonts') / name), size * SCALE)


def text(x, y, value, size, color=INK, bold=False, align='left'):
    face = font(size, bold)
    left, top, right, bottom = face.getbbox(value)
    width = right - left
    offset = {'left': 0, 'center': width / 2, 'right': width}[align]
    draw.text((x * SCALE - offset - left, y * SCALE - (top + bottom) / 2), value, fill=color, font=face)


def rounded(bounds, radius, color):
    draw.rounded_rectangle(tuple(round(x * SCALE) for x in bounds), radius * SCALE, fill=color)


def line(points, color, width=1):
    draw.line([(round(x * SCALE), round(y * SCALE)) for x, y in points], fill=color, width=round(width * SCALE), joint='curve')


def ring(x, y, radius, color, width=1.7):
    bounds = tuple(round(v * SCALE) for v in (x - radius, y - radius, x + radius, y + radius))
    draw.ellipse(bounds, outline=color, width=round(width * SCALE))


def arc(x, y, radius, start, end, color, width=1.6):
    bounds = tuple(round(v * SCALE) for v in (x - radius, y - radius, x + radius, y + radius))
    draw.arc(bounds, start, end, fill=color, width=round(width * SCALE))


def icon(name, x, y, color):
    def stroke(points):
        line([(x + a, y + b) for a, b in points], color, 1.8)

    if name == 'device':
        stroke([(-10, 0), (0, -9), (10, 0)])
        stroke([(-7, -2), (-7, 8), (-2, 8), (-2, 3), (2, 3), (2, 8), (7, 8), (7, -2)])
    elif name == 'access':
        stroke([(0, -9), (8, -6), (8, 1), (6, 5), (0, 9), (-6, 5), (-8, 1), (-8, -6), (0, -9)])
    elif name == 'modules':
        stroke([(-8, -6), (-3, -6), (-3, -9), (3, -9), (3, -6), (7, -6), (7, -2), (10, -2), (10, 3), (7, 3), (7, 8), (2, 8), (2, 5), (-3, 5), (-3, 8), (-8, 8), (-8, -6)])
    else:
        outline = []
        for index in range(32):
            angle = index * tau / 32
            radius = 9.5 if index % 4 in (0, 1) else 7.3
            outline.append((radius * cos(angle), radius * sin(angle)))
        stroke(outline + outline[:1])
        ring(x, y, 3, color)


# Android chrome and existing XEC artwork.
text(22, 24, '9:41', 12, bold=True)
for index, height in enumerate((3, 5, 7, 9)):
    rounded((324 + index * 3, 28 - height, 326 + index * 3, 28), 1, SECONDARY)
for radius in (7, 4):
    arc(344, 28, radius, 225, 315, SECONDARY, 1.2)
rounded((343, 26, 345, 28), 1, SECONDARY)
rounded((356, 20, 370, 28), 2, SECONDARY)
rounded((371, 22, 372, 26), 1, SECONDARY)
logo = Image.open(ROOT / 'manager/app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp').convert('RGBA')
logo.thumbnail((50 * SCALE, 50 * SCALE), Image.Resampling.LANCZOS)
im.paste(logo, (17 * SCALE, 62 * SCALE), logo)
text(76, 89, 'XECKernel', 27, bold=True)
text(216, 89, 'Ultra', 24, '#4166BF', True)
arc(325, 89, 7, 315, 610, SECONDARY)
line([(325, 82), (325, 89)], SECONDARY, 1.6)
arc(354, 89, 7, 45, 335, SECONDARY)
line([(361, 83), (361, 87), (357, 87)], SECONDARY, 1.6)

# The actual Xec home uses a status label, a primary title, a mode/SELinux subtitle,
# and the user's three customizable HomeStatStore cells. Compose them as a single
# branded Miuix-style status card, preserving its click and long-press affordances.
rounded((20, 130, 372, 333), 25, '#EAF1EB')
rounded((42, 153, 87, 176), 11, '#DCEADF')
text(64, 164, 'LKM', 11, SUCCESS, True, 'center')
text(42, 201, '内核正常运行', 26, bold=True)
text(43, 235, 'ROOT 已就绪', 12, SUCCESS, True)
# No separate checkmark: status is already explicit in the title and ROOT label.
# User-configurable three-stat matrix; defaults match the actual repository configuration.
line([(31, 260), (361, 260)], '#D5E0D7')
for center, value, label in ((82, '6.1.75', '内核'), (196, '31461', '管理器'), (309, '8', '超级用户')):
    text(center, 284, value, 18, bold=True, align='center')
    text(center, 311, label, 11, SECONDARY, align='center')
for x in (139, 253):
    line([(x, 271), (x, 320)], '#D5E0D7')

# The device card uses real DeviceSection rows and the project kernel version/TEE data.
text(23, 365, '设备', 13, SECONDARY, True)
rounded((20, 381, 372, 553), 20, PAPER)
for index, (label, value) in enumerate((('内核版本', '6.1.75'), ('TEE 实现', 'TEE simulator'))):
    y = 413 + index * 53
    text(39, y, label, 12)
    text(350, y, value, 11, SECONDARY, align='right')
    line([(39, y + 26), (353, y + 26)], DIVIDER)
text(39, 520, '设备型号', 12)
text(350, 520, '本机型号', 11, SECONDARY, align='right')
# Existing floating Xc8Dock tabs; no unsupported separate security-page section.
rounded((24, 751, 368, 813), 31, '#EEF0EC')
rounded((28, 757, 106, 807), 25, SOFT)
for name, label, x in (('device', '设备', 67), ('access', '超级用户', 151), ('modules', '模块', 235), ('settings', '设置', 319)):
    color = ACCENT_INK if name == 'device' else SECONDARY
    icon(name, x, 775, color)
    text(x, 795, label, 9, color, name == 'device', 'center')
rounded((146, 830, 246, 834), 2, INK)

im.save(ROOT / 'artifacts/xecpro-home-concept.png', optimize=True)
