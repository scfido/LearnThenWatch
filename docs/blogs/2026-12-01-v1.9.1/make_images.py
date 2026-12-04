# -*- coding: utf-8 -*-
"""生成 v1.9.1 发音更新推文的封面与正文示意卡。

路径全部相对脚本所在目录，改文案后在本目录重跑即可。
字体用系统环境变量定位，不写死本机绝对路径。
"""
import os
import random
from PIL import Image, ImageDraw, ImageFont

BASE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(BASE, "images")
os.makedirs(OUT, exist_ok=True)

_WINDIR = os.environ.get("WINDIR", r"C:\Windows")
FONT_B = os.path.join(_WINDIR, "Fonts", "msyhbd.ttc")
FONT_R = os.path.join(_WINDIR, "Fonts", "msyh.ttc")

BG = (245, 234, 211)
GREEN = (31, 91, 69)
ORANGE = (231, 162, 59)
BLUE = (138, 184, 198)
SCREEN = (220, 233, 220)
DARK = (58, 62, 50)
WHITE = (255, 253, 247)
WOOD = (193, 145, 96)
LEAF = (38, 92, 70)
SOFT = (120, 130, 115)
FOCUS = (133, 214, 156)
CREAM = (239, 224, 194)

SS = 4


def S(v):
    return int(round(v * SS))


def F(path, size):
    return ImageFont.truetype(path, S(size))


def rr(d, box, r, fill, outline=None, width=1):
    d.rounded_rectangle([S(box[0]), S(box[1]), S(box[2]), S(box[3])],
                        radius=S(r), fill=fill, outline=outline, width=S(width))


def el(d, box, fill, outline=None, width=1):
    d.ellipse([S(box[0]), S(box[1]), S(box[2]), S(box[3])],
              fill=fill, outline=outline, width=S(width))


def tx(d, xy, s, f, fill, anchor=None):
    d.text((S(xy[0]), S(xy[1])), s, font=f, fill=fill, anchor=anchor)


def paper(d, w, h):
    d.rectangle([0, 0, S(w), S(h)], fill=BG)
    random.seed(7)
    for _ in range(int(w * h / 260)):
        x, y = random.randint(0, w), random.randint(0, h)
        el(d, (x, y, x + 1.2, y + 1.2), (238, 226, 202))


def wrap(d, text, f, maxw):
    lines, cur = [], ""
    for ch in text:
        if d.textlength(cur + ch, font=f) / SS > maxw and cur:
            lines.append(cur)
            cur = ch
        else:
            cur += ch
    if cur:
        lines.append(cur)
    return lines


def lines(d, xy, text, f, fill, maxw, lh):
    for i, line in enumerate(wrap(d, text, f, maxw)):
        tx(d, (xy[0], xy[1] + i * lh), line, f, fill)


def bird(d, x=430, y=236):
    """品牌小鸟，站在电视柜左侧。"""
    d.polygon([(S(x), S(y + 42)), (S(x - 16), S(y + 50)), (S(x), S(y + 58))], fill=(24, 78, 58))
    el(d, (x - 4, y + 12, x + 44, y + 66), GREEN)
    el(d, (x + 8, y + 30, x + 40, y + 62), SCREEN)
    el(d, (x - 2, y + 30, x + 20, y + 52), (24, 78, 58))
    el(d, (x + 24, y + 22, x + 34, y + 32), WHITE)
    el(d, (x + 28, y + 26, x + 32, y + 30), DARK)
    d.polygon([(S(x + 42), S(y + 32)), (S(x + 55), S(y + 36)), (S(x + 42), S(y + 41))], fill=ORANGE)
    rr(d, (x + 14, y + 6, x + 38, y + 14), 3, ORANGE)
    rr(d, (x + 20, y, x + 34, y + 8), 2, ORANGE)
    d.line([S(x + 14), S(y + 66), S(x + 14), S(y + 72)], fill=ORANGE, width=S(3))
    d.line([S(x + 30), S(y + 66), S(x + 30), S(y + 72)], fill=ORANGE, width=S(3))


def sound_badge(d, box=(756, 28, 832, 104)):
    """右上橙色徽章：白色声波。"""
    el(d, box, ORANGE)
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    rr(d, (cx - 15, cy - 6, cx - 10, cy + 6), 2, WHITE)
    for k, (w, h) in enumerate(((24, 18), (34, 27), (44, 36))):
        d.arc([S(cx - 3 - w / 2), S(cy - h / 2), S(cx - 3 + w / 2), S(cy + h / 2)],
              -65, 65, fill=WHITE, width=S(3))


def plant(d, x=848, y=238):
    rr(d, (x - 4, y + 44, x + 38, y + 80), 5, WOOD)
    rr(d, (x - 8, y + 40, x + 42, y + 48), 3, (170, 122, 76))
    for dx, dy, a in ((8, 26, -28), (26, 16, 24), (14, 4, -8), (30, 34, 40)):
        el(d, (x + dx - 8, y + dy - 14, x + dx + 10, y + dy + 8), LEAF)


def cover():
    w, h = 900, 383
    img = Image.new("RGB", (S(w), S(h)), BG)
    d = ImageDraw.Draw(img)
    paper(d, w, h)

    # 左侧文字区
    rr(d, (46, 32, 202, 62), 15, ORANGE)
    tx(d, (60, 39), "v1.9.1 · 2026.12.01", F(FONT_B, 12), WHITE)
    tx(d, (46, 84), "学后看 · 电视英语", F(FONT_B, 34), GREEN)
    lines(d, (46, 140), "这一版，把发音重新读了一遍", F(FONT_B, 21), DARK, 330, 32)
    rr(d, (46, 214, 78, 218), 2, ORANGE)
    tx(d, (46, 230), "先学一轮英语，再看一会儿电视", F(FONT_R, 16), GREEN)
    tx(d, (46, 338), "词和例句，英式美式都换了新的", F(FONT_R, 12), SOFT)

    # 右侧电视
    rr(d, (424, 60, 828, 292), 22, GREEN)
    rr(d, (444, 80, 808, 264), 10, SCREEN)
    rr(d, (598, 292, 654, 306), 3, GREEN)
    rr(d, (566, 306, 686, 316), 4, (24, 78, 58))
    # 电视旋钮
    el(d, (790, 276, 802, 288), ORANGE)

    # 屏幕里的词卡
    rr(d, (476, 112, 686, 232), 12, WHITE)
    tx(d, (500, 130), "ship", F(FONT_B, 40), GREEN)
    rr(d, (500, 186, 566, 190), 2, FOCUS)
    tx(d, (500, 198), "听一听", F(FONT_R, 13), SOFT)
    # 卡片右侧三条声波
    for i, (x0, hh) in enumerate(((706, 26), (734, 50), (762, 34))):
        cy = 172
        rr(d, (x0, cy - hh / 2, x0 + 8, cy + hh / 2), 4, ORANGE if i != 1 else BLUE)
    sound_badge(d)
    bird(d)
    plant(d)

    img.resize((w, h), Image.LANCZOS).save(os.path.join(OUT, "cover.png"))
    print("cover.png 900x383")


def listen():
    w, h = 900, 560
    img = Image.new("RGB", (S(w), S(h)), BG)
    d = ImageDraw.Draw(img)
    paper(d, w, h)

    tx(d, (46, 36), "容易听糊的几类，我都单独试了", F(FONT_B, 26), GREEN)
    tx(d, (46, 78), "同一句话，几种读法并排放着，英式美式各来一遍", F(FONT_R, 14), SOFT)

    cards = [
        ("1", "单独的词和短语", "Apple. / Sixth. / Clothes.", "听首尾音有没有丢、多读或截断"),
        ("2", "相近的一对词", "Ship. Sheep. / Live. Leave.", "听相近的元音和辅音能不能分辨"),
        ("3", "完整的句子", "I have a red apple\nand a green apple.", "听漏词、重复和吞音"),
        ("4", "一整段话", "Good morning! Are you ready\nto learn some new words?", "听语气、节奏、重音和停顿"),
    ]
    for i, (num, title, sample, note) in enumerate(cards):
        x = 46 + (i % 2) * 428
        y = 122 + (i // 2) * 200
        rr(d, (x, y, x + 388, y + 176), 14, WHITE, outline=(214, 224, 208), width=2)
        el(d, (x + 20, y + 18, x + 48, y + 46), ORANGE)
        tx(d, (x + 34, y + 25), num, F(FONT_B, 15), WHITE, anchor="mm")
        tx(d, (x + 60, y + 23), title, F(FONT_B, 18), GREEN)
        for j, line in enumerate(sample.split("\n")):
            tx(d, (x + 22, y + 68 + j * 24), line, F(FONT_R, 15), DARK)
        rr(d, (x + 22, y + 122, x + 52, y + 125), 2, FOCUS)
        tx(d, (x + 22, y + 136), note, F(FONT_R, 13), SOFT)

    tx(d, (46, 526), "示意卡，不是应用界面截图", F(FONT_R, 12), SOFT)
    img.resize((w, h), Image.LANCZOS).save(os.path.join(OUT, "listen.png"))
    print("listen.png 900x560")


if __name__ == "__main__":
    cover()
    listen()
