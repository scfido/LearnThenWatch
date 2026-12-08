# 离线课程与覆盖说明

内容版本 `2026.11.29`。课程以 Cambridge 2025 年 8 月的 KET、PET 参考词表确定范围，使用自己的主题顺序和练习，不包含官方 PDF、试题、例句或商标素材。

| 项目 | KET | PET |
| --- | ---: | ---: |
| 从参考 PDF 解析的头词/词性记录 | 1,733 | 3,113 |
| 归一化后的课程学习项 | 1,715 | 3,100 |
| 有自然例句的学习项 | 1,162 | 1,709 |
| 明确标记的词义卡学习项 | 553 | 1,391 |

PET 包含与 KET 重合的基础词，表中按阶段分别统计。变体和同头词不同词性的来源记录归并到同一个学习项；`May`/`may`、`Miss`/`miss` 等不同意义的大小写形式单独保存。

原头词、规范词和学习 ID 见[覆盖映射](../app/src/main/assets/licenses/reference-coverage.tsv)。覆盖统计以参考头词为单位，尚未逐个拆分全部义项。

## 内容来源与练习边界

- 中文释义来自 ECDICT 仓库的 MIT 授权数据，并进行词性选择、常见意义简化和针对性纠错。完整许可证随 APK 保存在 `app/src/main/assets/licenses/ECDICT-LICENSE.txt`。
- 713 个阶段内学习项使用本项目原创双语例句；其余自然例句来自 Tatoeba/ManyThings 的英中句对，按目标词、长度、中文意义和敏感内容规则挑选。逐句作者与句子 ID 保存在 `sentence-attribution.tsv`，许可证为 CC BY 2.0 France；中文做繁简转换。
- 暂无合适自然句的词条保留明确的 `Meaning: 单词` 词义卡，只用于认词和听辨。`VocabularyCatalog.Item.naturalExample()` 可区分二者，不能把词义卡机械挖空当作例句或语境题。
- 语料句与目标词的意义匹配经过自动检查和抽查，全量逐句语义与难度审校尚待完成。

## 英式音标、离线发音和插画

全量词条附英式 IPA。选用新版人教七年级上册中常见的英式发音与标音习惯，例如 `class /klɑːs/`。以 eSpeak NG 英式发音为基础，参考 ECDICT 和词光音标，按本课词义修订多音词、缩写和短语。 [人教版教材](https://basic.smartedu.cn/tchMaterial/detail?catalogType=tchMaterial&contentId=33f98190-ed21-f303-9657-d29d792f27a9&contentType=assets_document&subCatalog=dzjc)

英式和美式各有 3,187 个去重后的词及短语 MP3、1,700 个去重后的自然例句 MP3。豆包 TTS 3.0 按原文和口音语言代码合成，音频随应用离线播放。家长可切换朗读口音，课程显示的音标仍为英式。

`assets/audio/pronunciations.json` 按课程 ID 记录两种口音的 `word` 和 `sentence` 路径。应用按家长所选口音从索引读取相对于 `assets` 的播放路径。文件按 `audio/en-gb`、`audio/en-us` 分组，各有 `words`、`sentences` 子目录。词义卡的 `sentence` 为 `null`。

认识新词和课程词卡提供离线配图，共 2,076 张插画，覆盖 KET 的 1,193 个词条和 PET 的 1,964 个词条。其中 54 张取自词光，「课程与内容来源」列出署名。 [插画来源记录](../app/src/main/assets/licenses/illustration-attribution.tsv) · [词光 CC BY 4.0 授权](https://github.com/designfuchen/word-atlas/blob/c7bc4eef9fd93a09e84be584044ec441bac0b47b/CONTENT_LICENSE.md)

新增的 2,022 张 KET、PET 生成插画按课程任务表批量匹配词条，已校验文件可读取及引用完整性。画面与目标词义是否相符，尚未逐张人工审核。

课程生成配图的清单格式、出图要求、增量规则和发布路径见[课程配图任务规范](COURSE-ILLUSTRATIONS.md)。

## 复现与检查

完整重建课程表和插画使用 Python 与 `tools/requirements-content.txt` 中的可选依赖。源文件存入被忽略的 `build/content-source`，源 URL 与 SHA-256 保存在 `coverage.json`。课程表准备工具仍用原 Cori 流程生成 IPA 和中间音频，需将 [Cori v1.0.0 模型](https://huggingface.co/rhasspy/piper-voices/tree/v1.0.0/en/en_GB/cori/medium) 的 ONNX 文件和 JSON 配置放入 `build/content-voice`，并使用词光仓库的 `c7bc4eef9fd93a09e84be584044ec441bac0b47b` 提交。随后用豆包批量命令生成并复制最终音频。仅重建发音时，可直接运行下面两条 pnpm 命令。合成需要在 LearnThenWatch-TTS 项目的 `.env` 中配置豆包凭据。

```powershell
pip install -r tools/requirements-content.txt
python tools/generate_curriculum.py --download
python tools/build_course_media.py --atlas D:/Sources/word-atlas --curriculum build/content-source/curriculum-base.tsv
pnpm --dir ../LearnThenWatch-TTS tts course --model doubao-seed-tts-3-0 --all
pnpm --dir ../LearnThenWatch-TTS tts course --model doubao-seed-tts-3-0 --publish-only
python tools/validate_curriculum.py --decode-audio
```

`tools/editorial.tsv` 保存词义和例句修订，`tools/pronunciation_overrides.tsv` 保存发音校订，`tools/illustrations.tsv` 保存通过审核的插画对应关系。词条 ID 由规范词确定。APK 使用生成后的课程表、MP3 和 WebP。
