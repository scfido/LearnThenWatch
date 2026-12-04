# -*- coding: utf-8 -*-
"""从 md 的 ARTICLE 区块生成可粘贴到公众号编辑器的 HTML。

图片与录音均内嵌 base64，本地打开就能看图、听录音。
公众号编辑器会过滤 <audio> 标签：发布时请在后台把 audio/ 里的
MP3 上传成音频素材，再替换掉对应的预览卡片。
路径全部相对脚本所在目录，改文案后在本目录重跑即可。
"""
import os
import re
import html
import base64

BASE = os.path.dirname(os.path.abspath(__file__))
MD = os.path.join(BASE, "学后看-v1.9.1-公众号文章.md")
HTML = os.path.join(BASE, "学后看-v1.9.1-公众号文章.html")

TITLE = "学后看 · 电视英语：这一版，把发音重新读了一遍"
SUMMARY = ("11 月 30 日刚加了离线例句朗读和英式 / 美式切换，12 月 1 日又把课程里的单词和例句发音整套重做了一遍。"
           "为什么换、怎么挑的，附两组可以点开听的录音和一页试听对照，以及已经装过的怎么升级。")

src = open(MD, encoding="utf-8").read()
article = src.split("<!-- ARTICLE_START -->")[1].split("<!-- ARTICLE_END -->")[0].strip()


def datauri(rel):
    p = os.path.join(BASE, rel.replace("/", os.sep))
    ext = os.path.splitext(p)[1].lower()
    mime = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg",
            ".mp3": "audio/mpeg"}[ext]
    with open(p, "rb") as f:
        return "data:%s;base64,%s" % (mime, base64.b64encode(f.read()).decode())


def inline(s):
    return re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", html.escape(s, quote=False))


P = ('style="margin:0 0 18px;font-size:16px;line-height:1.85;'
     'color:#333;letter-spacing:.3px;"')
H3 = ('style="margin:34px 0 16px;padding-left:12px;border-left:4px solid #E7A23B;'
      'font-size:18px;line-height:1.5;color:#1F5B45;font-weight:700;"')
SMALL = 'style="margin:0 0 18px;font-size:13px;line-height:1.8;color:#999;"'
CAP = 'style="margin:-8px 0 24px;text-align:center;font-size:13px;color:#999;"'

out, in_ol = [], False
for raw in article.splitlines():
    line = raw.strip()
    if not line:
        if in_ol:
            out.append("</ol>")
            in_ol = False
        continue

    m = re.fullmatch(r"<!-- AUDIO: (.+?) \| (.+?) -->", line)
    if m:
        if in_ol:
            out.append("</ol>")
            in_ol = False
        path, label = m.group(1), html.escape(m.group(2), quote=False)
        out.append(
            '<div style="margin:0 0 14px;padding:14px 16px;background:#F3F8F1;'
            'border:1px solid #D8E8D8;border-radius:8px;">'
            '<div style="margin-bottom:8px;font-size:14px;font-weight:700;color:#1F5B45;">'
            '%s</div>'
            '<audio controls preload="none" src="%s" style="width:100%%;height:36px;">'
            '浏览器不支持音频播放</audio></div>' % (label, datauri(path)))
        continue

    m = re.fullmatch(r"!\[(.*?)\]\((.*?)\)", line)
    if m:
        if in_ol:
            out.append("</ol>")
            in_ol = False
        alt, rel = m.group(1), m.group(2)
        out.append('<img src="%s" alt="%s" style="width:100%%;border-radius:6px;'
                   'margin:22px 0 8px;display:block;" />' % (datauri(rel), alt))
        out.append('<p %s>%s</p>' % (CAP, alt))
        continue

    m = re.fullmatch(r"\*\*(.+?)\*\*", line)
    if m:
        if in_ol:
            out.append("</ol>")
            in_ol = False
        out.append("<h3 %s>%s</h3>" % (H3, inline(m.group(1))))
        continue

    m = re.match(r"^\d+\.\s+(.*)$", line)
    if m:
        if not in_ol:
            out.append('<ol style="margin:0 0 20px;padding-left:22px;color:#333;'
                       'font-size:16px;line-height:1.85;">')
            in_ol = True
        out.append('<li style="margin-bottom:8px;">%s</li>' % inline(m.group(1)))
        continue

    if in_ol:
        out.append("</ol>")
        in_ol = False
    sty = SMALL if (line.startswith("（") or line.startswith("github.com")
                    or line.startswith("scfido.github.io")) else P
    out.append("<p %s>%s</p>" % (sty, inline(line)))

if in_ol:
    out.append("</ol>")
body = "\n".join(out)

cover_uri = datauri("images/cover.png")

doc = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>学后看 · 电视英语 · v1.9.1 公众号文章</title>
<style>
  body{margin:0;padding:28px 12px 60px;background:#f2f2f0;
       font-family:-apple-system,BlinkMacSystemFont,"Microsoft YaHei",sans-serif;}
  .wrap{max-width:720px;margin:0 auto;}
  .note{background:#FFF8E6;border:1px solid #EBD9AC;border-radius:8px;
        padding:18px 22px;margin-bottom:22px;font-size:14px;line-height:1.8;color:#6b5b3a;}
  .note b{color:#1F5B45;}
  .note ul{margin:8px 0 0;padding-left:20px;}
  .paper{background:#fff;border-radius:8px;padding:34px 30px 48px;
         box-shadow:0 2px 12px rgba(0,0,0,.06);}
  .cover{width:100%%;border-radius:6px;display:block;margin:0 0 28px;}
</style>
</head>
<body>
<div class="wrap">
  <div class="note">
    <div><b>标题</b>：%(title)s</div>
    <div style="margin-top:6px;"><b>摘要</b>：%(summary)s</div>
    <div style="margin-top:10px;"><b>发布前注意</b></div>
    <ul>
      <li>下面的封面图在后台单独上传，不要连白纸区域一起复制。</li>
      <li>白纸区域里的 4 个音频卡片是<b>本地预览</b>（录音已内嵌，打开本文件即可试听）。公众号编辑器会过滤音频标签，发布时请在后台「音频」上传 <code>audio/</code> 里的对应 MP3，再替换掉卡片；标题按源稿第七节的清单填。</li>
      <li>试听页与项目地址保持纯文本，公众号正文外链不可点。</li>
      <li>粘贴后手机端预览一次，确认图片在位、音频能播。</li>
    </ul>
  </div>
  <div class="paper">
    <img class="cover" src="%(cover)s" alt="封面" />
%(body)s
  </div>
</div>
</body>
</html>
""" % {"title": html.escape(TITLE), "summary": html.escape(SUMMARY),
       "cover": cover_uri, "body": body}

with open(HTML, "w", encoding="utf-8") as f:
    f.write(doc)
print("HTML:", os.path.basename(HTML), len(doc), "chars")
