# 第三方内容与工具声明

本项目原创代码、原创界面和文档使用 [MIT](LICENSE)。以下内容保留各自许可；根目录 MIT 不覆盖第三方原有权利声明。

| 内容 | 来源与许可 | 项目内声明 |
| --- | --- | --- |
| 中文释义 | [ECDICT](https://github.com/skywind3000/ECDICT)，MIT | [完整许可](app/src/main/assets/licenses/ECDICT-LICENSE.txt) |
| 部分双语例句 | [Tatoeba](https://tatoeba.org)，经 [ManyThings](https://www.manythings.org/anki/) 整理，CC BY 2.0 France | [逐句作者与 ID](app/src/main/assets/licenses/sentence-attribution.tsv)、[CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/) |
| 课程范围参考 | Cambridge A2 Key / B1 Preliminary 词表 | [参考范围与声明](app/src/main/assets/licenses/NOTICE.txt)；未打包官方 PDF、试题、官方例句或标志，无官方背书 |
| 离线词句音频 | [Klein-TTS X1.5 Pro](https://huggingface.co/klein-ml/Klein-TTS-X1.5-Pro)，Apache-2.0。开发机使用 Isabella 和 Sarah 合成 | [发音来源声明](app/src/main/assets/licenses/English-Pronunciation.txt) · [Apache-2.0 正文](LICENSES/Apache-2.0.txt) |
| 课程重建工具 | [Piper 1.8.0](https://github.com/OHF-Voice/piper1-gpl/blob/v1.8.0/COPYING) 与 Bryce Beattie 以公有领域发布的 [Cori 英式语音模型](https://brycebeattie.com/files/tts/) | 生成课程 IPA 和中间音频，再由 Klein-TTS 生成最终音频 |
| Gradle Wrapper | [Gradle](https://github.com/gradle/gradle)，Apache-2.0 | Wrapper 脚本保留原版权头；[Apache-2.0 正文](LICENSES/Apache-2.0.txt) |
| 构建与测试依赖 | Android Gradle Plugin / JUnit 4，Apache-2.0 / EPL-1.0 | 通过构建仓库下载，仅供开发；[JUnit 许可](https://github.com/junit-team/junit4/blob/main/LICENSE-junit.txt) |

中文语料经过繁简转换；所选词义经过简化和订正。逐句署名、来源下载摘要、覆盖映射和审核状态随 APK 的 `assets/licenses` 一并发布，应用「课程与内容来源」可查看相关声明。

内容再分发应保留对应声明与署名。完整来源、合成过程和审核边界见 [课程文档](docs/CONTENT.md)。
