# -*- coding: utf-8 -*-
"""生成 v1.8.1 公众号文章封面与正文配图（改文案后在本目录重跑即可）。

路径全部相对脚本所在目录；界面源图为用户提供的 images/*.png，插画取自
../../../app/src/main/assets/illustrations/。字体用系统环境变量定位，不写死本机路径。
"""
import os
import random
from PIL import Image, ImageDraw, ImageFont

BASE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(BASE, "images")
ASSETS = os.path.normpath(os.path.join(BASE, "..", "..", "..", "app", "src", "main", "assets", "illustrations"))
os.makedirs(OUT, exist_ok=True)

_WINDIR = os.environ.get("WINDIR", r"C:\Windows")
FONT_B = os.path.join(_WINDIR, "Fonts", "msyhbd.ttc")
FONT_R = os.path.join(_WINDIR, "Fonts", "msyh.ttc")

BG = (245, 234, 211)
GREEN = (31, 91, 69)
ORANGE = (231, 162, 59)
BLUE = (138, 184, 198)
SCREEN = (220, 233, 220)
CREAM = (239, 224, 194)
DARK = (58, 62, 50)
WHITE = (255, 253, 247)
WOOD = (193, 145, 96)
LEAF = (38, 92, 70)
SOFT = (120, 130, 115)
FOCUS = (133, 214, 156)
CHARCOAL = (18, 22, 20)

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


NO_START = "，。、；：）」』！？%.）"
NO_END = "（「『"


def wrap(d, text, f, maxw):
    """按像素宽度折行，并避开行首标点。"""
    lines, cur = [], ""
    for ch in text:
        if d.textlength(cur + ch, font=f) / SS > maxw and cur:
            if ch in NO_START and cur:
                lines.append(cur[:-1])
                cur = cur[-1] + ch
            elif cur[-1] in NO_END:
                lines.append(cur[:-1])
                cur = cur[-1] + ch
            else:
                lines.append(cur)
                cur = ch
        else:
            cur += ch
    if cur:
        lines.append(cur)
    return lines


def bird(d, x=448, y=230):
    """品牌小鸟，左下角相对坐标可平移。"""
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


def clock_badge(d, box=(770, 34, 838, 102)):
    """右上橙色徽章：指向 3:00 的白色时钟，呼应凌晨 3 点。"""
    el(d, box, ORANGE)
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    el(d, (cx - 20, cy - 20, cx + 20, cy + 20), None, WHITE, 3)
    el(d, (cx - 2, cy - 19, cx + 2, cy - 15), WHITE)
    el(d, (cx + 17, cy - 2, cx + 21, cy + 2), WHITE)
    el(d, (cx - 2, cy + 15, cx + 2, cy + 19), WHITE)
    el(d, (cx - 21, cy - 2, cx - 17, cy + 2), WHITE)
    d.line([S(cx), S(cy), S(cx), S(cy - 10)], fill=WHITE, width=S(3))
    d.line([S(cx), S(cy), S(cx + 13), S(cy)], fill=WHITE, width=S(3))
    el(d, (cx - 2.5, cy - 2.5, cx + 2.5, cy + 2.5), WHITE)


# ---------------- 封面 900 x 383 ----------------
def cover():
    W, H = 900, 383
    im = Image.new("RGB", (S(W), S(H)), BG)
    d = ImageDraw.Draw(im)
    paper(d, W, H)

    el(d, (450, 8, 880, 372), CREAM)

    # 电视柜与绿植
    rr(d, (468, 300, 832, 332), 8, WOOD)
    d.rectangle([S(560), S(304), S(562), S(329)], fill=(170, 125, 80))
    d.rectangle([S(740), S(304), S(742), S(329)], fill=(170, 125, 80))
    el(d, (600, 314, 607, 321), (240, 215, 180))
    el(d, (690, 314, 697, 321), (240, 215, 180))
    rr(d, (487, 332, 502, 346), 2, (170, 125, 80))
    rr(d, (798, 332, 813, 346), 2, (170, 125, 80))
    d.line([S(866), S(286), S(866), S(248)], fill=LEAF, width=S(3))
    el(d, (852, 232, 872, 272), LEAF)
    el(d, (834, 242, 854, 278), LEAF)
    el(d, (872, 244, 892, 278), LEAF)
    rr(d, (846, 282, 892, 288), 2, (205, 165, 120))
    rr(d, (850, 288, 888, 318), 4, (190, 150, 110))

    # 电视机
    rr(d, (503, 70, 792, 290), 16, GREEN)
    rr(d, (519, 86, 776, 264), 8, SCREEN)

    # 屏幕内：左词卡 + 右插画
    rr(d, (536, 104, 650, 246), 10, WHITE)
    tx(d, (550, 118), "book", F(FONT_B, 25), GREEN)
    tx(d, (550, 152), "/bʊk/", F(FONT_R, 15), SOFT)
    tx(d, (550, 178), "书", F(FONT_B, 17), GREEN)
    rr(d, (550, 206, 636, 210), 2, CREAM)
    rr(d, (550, 218, 620, 222), 2, CREAM)
    rr(d, (550, 230, 630, 234), 2, CREAM)
    rr(d, (658, 104, 760, 246), 10, CREAM)
    src = os.path.join(ASSETS, "book.webp")
    if os.path.exists(src):
        art = Image.open(src).convert("RGB")
        side = min(art.size)
        art = art.crop(((art.width - side) // 2, (art.height - side) // 2,
                        (art.width + side) // 2, (art.height + side) // 2))
        art = art.resize((S(98), S(138)), Image.LANCZOS)
        im.paste(art, (S(660), S(106)))
        rr(d, (658, 104, 760, 246), 10, None, WHITE, 2)

    # 屏幕底部按钮与指示灯
    rr(d, (536, 250, 620, 258), 3, BLUE)
    rr(d, (628, 250, 760, 258), 3, FOCUS)
    el(d, (549, 274, 556, 281), ORANGE)
    el(d, (562, 274, 569, 281), BLUE)
    el(d, (575, 274, 582, 281), GREEN)
    rr(d, (628, 290, 668, 300), 3, GREEN)
    rr(d, (598, 298, 698, 307), 4, GREEN)

    clock_badge(d)
    bird(d)

    # 左侧文字
    rr(d, (48, 42, 246, 76), 17, ORANGE)
    tx(d, (64, 50), "v1.8.1 · 2026.11.29", F(FONT_B, 14), WHITE)
    tx(d, (48, 100), "学后看 · 电视英语", F(FONT_B, 38), GREEN)
    rr(d, (48, 168, 104, 174), 3, ORANGE)
    tx(d, (48, 186), "孩子说没学过就考", F(FONT_R, 21), DARK)
    tx(d, (48, 216), "这回先认一遍再答", F(FONT_R, 21), DARK)
    tx(d, (48, 256), "先学一轮英语，再看一会儿电视", F(FONT_R, 17), SOFT)
    tx(d, (48, 286), "这版从孩子的一句话改起", F(FONT_R, 15), SOFT)
    tx(d, (48, 330), "LearnThenWatch · 开源电视英语学习", F(FONT_R, 14), GREEN)

    im.resize((W, H), Image.LANCZOS).save(os.path.join(OUT, "cover.png"))
    print("cover.png", W, H)


# ---------------- 更新速览 900 x 470 ----------------
def updates():
    W, H = 900, 470
    im = Image.new("RGB", (S(W), S(H)), BG)
    d = ImageDraw.Draw(im)
    paper(d, W, H)

    tx(d, (44, 26), "这版为什么改", F(FONT_B, 28), GREEN)
    tx(d, (44, 68), "2026.11.29  ·  都是用过之后冒出来的话和事", F(FONT_R, 14), SOFT)

    cards = [
        (44, 100, ORANGE, "01", "他说没学过就考",
         "每轮先认一遍新词，认完才出题。左键再听一遍，确认键翻下一张；中途退出，下次接着来。"),
        (460, 100, BLUE, "02", "和学校里对得上",
         "词卡和题目都标了英式音标，朗读也换成英式读音，尽量跟课堂里常见的读音一致。"),
        (44, 276, FOCUS, "03", "词卡旁边多张图",
         "挑对得上词义的词配了插画，认词不再只有一行字。不是每个词都有，来源写在应用里。"),
        (460, 276, GREEN, "04", "朋友来玩那天",
         "管控可以临时放开，到电视当地时间下一次凌晨 3 点自己恢复，不用惦记着再开回来。"),
    ]
    for x, y, accent, num, title, body in cards:
        rr(d, (x, y, x + 396, y + 160), 14, WHITE)
        rr(d, (x, y, x + 396, y + 8), 4, accent)
        el(d, (x + 18, y + 22, x + 54, y + 58), accent)
        tx(d, (x + 36, y + 40), num, F(FONT_B, 16), WHITE if accent != FOCUS else CHARCOAL, anchor="mm")
        tx(d, (x + 66, y + 26), title, F(FONT_B, 19), GREEN)
        ty = y + 66
        for line in wrap(d, body, F(FONT_R, 14), 340):
            tx(d, (x + 22, ty), line, F(FONT_R, 14), DARK)
            ty += 22

    tx(d, (44, 448), "学后看 · 电视英语 ｜ LearnThenWatch ｜ 先学一轮英语，再看一会儿电视", F(FONT_R, 13), SOFT)
    im.resize((W, H), Image.LANCZOS).save(os.path.join(OUT, "updates.png"))
    print("updates.png", W, H)


# ---------------- 暂停管控示意 900 x 430 ----------------
def pause_card():
    W, H = 900, 430
    im = Image.new("RGB", (S(W), S(H)), BG)
    d = ImageDraw.Draw(im)
    paper(d, W, H)

    tx(d, (44, 26), "朋友来玩，先放开一会儿", F(FONT_B, 27), GREEN)
    tx(d, (44, 68), "家长配置 → 观看管控，按一下遥控器确认键", F(FONT_R, 15), SOFT)

    steps = [
        (44, "① 现在", "按确认键暂停", "临时放开，不用先关掉"),
        (330, "② 电视当地时间", "下一次凌晨 3:00", "自己恢复，不用再手动开"),
        (616, "③ 想提前", "再按一次确认键", "随时收回来，不必等到凌晨"),
    ]
    for x, tag, main, sub in steps:
        rr(d, (x, 106, x + 240, 236), 14, WHITE)
        rr(d, (x, 106, x + 240, 114), 4, ORANGE if x == 330 else GREEN)
        tx(d, (x + 20, 128), tag, F(FONT_R, 14), SOFT)
        tx(d, (x + 20, 158), main, F(FONT_B, 20), GREEN)
        ty = 192
        for line in wrap(d, sub, F(FONT_R, 14), 200):
            tx(d, (x + 20, ty), line, F(FONT_R, 14), DARK)
            ty += 21
    tx(d, (292, 118), "→", F(FONT_B, 24), ORANGE, anchor="mm")
    tx(d, (578, 118), "→", F(FONT_B, 24), ORANGE, anchor="mm")

    rr(d, (44, 256, 856, 384), 14, CREAM)
    tx(d, (66, 274), "几件顺手说清楚的", F(FONT_B, 18), GREEN)
    notes = [
        "恢复按电视自己的本地时间算；中间关了电视，原定的时间也留着。",
        "以前设成一直关着的，升级到这一版后会恢复开启。",
        "暂停只放开观看，学了多少、每天的上限和原来的设置都不动。",
    ]
    ty = 308
    for n in notes:
        el(d, (68, ty + 7, 76, ty + 15), ORANGE)
        tx(d, (88, ty), n, F(FONT_R, 15), DARK)
        ty += 26

    tx(d, (44, 402), "示意图 ｜ 实际操作路径与状态文字以电视上 1.8.1 界面为准", F(FONT_R, 13), SOFT)
    im.resize((W, H), Image.LANCZOS).save(os.path.join(OUT, "pause-card.png"))
    print("pause-card.png", W, H)


# ---------------- 用户截图压缩 / 加栏 ----------------
def from_user():
    jobs = [
        ("认识新词.png", "new-word.jpg", 1200),
        ("学习界面增加音标.png", "ipa.jpg", 1200),
    ]
    for src, dst, width in jobs:
        p = os.path.join(OUT, src)
        im = Image.open(p).convert("RGB")
        h = int(round(im.height * width / im.width))
        im.resize((width, h), Image.LANCZOS).save(os.path.join(OUT, dst), quality=84, optimize=True)
        print(dst, width, h)

    # 插画索引：上下加标题栏与署名栏
    p = os.path.join(OUT, "插画缩略图.png")
    art = Image.open(p).convert("RGB")
    W = art.width
    head, foot = 76, 62
    canvas = Image.new("RGB", (W, head + art.height + foot), BG)
    canvas.paste(art, (0, head))
    d = ImageDraw.Draw(canvas)
    d.rectangle([0, 0, W, head], fill=BG)
    d.rectangle([0, head + art.height, W, head + art.height + foot], fill=BG)
    # 这张画布是原始尺寸（未超采样），直接用原生坐标与字号，不要走 tx()/F()
    f_title = ImageFont.truetype(FONT_B, 24)
    f_sub = ImageFont.truetype(FONT_R, 14)
    f_note = ImageFont.truetype(FONT_R, 15)
    f_small = ImageFont.truetype(FONT_R, 13)
    d.text((18, 12), "给词卡配上了插画", font=f_title, fill=GREEN)
    d.text((18, 46), "认词的时候，旁边多一张图", font=f_sub, fill=SOFT)
    y = head + art.height + 12
    d.text((18, y), "插画来自「词光」，来源写在应用「家长配置 → 课程与内容来源」", font=f_note, fill=DARK)
    d.text((18, y + 26), "学后看 · 电视英语 ｜ 先学一轮英语，再看一会儿电视", font=f_small, fill=SOFT)
    canvas.save(os.path.join(OUT, "illustrations.jpg"), quality=86, optimize=True)
    print("illustrations.jpg", canvas.size)


if __name__ == "__main__":
    cover()
    updates()
    pause_card()
    from_user()
