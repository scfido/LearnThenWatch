# 课程插图

KET 和 PET 各自维护配图决定、生成配方和审核映射。课程维护文件放在 App 仓库。候选图和生成回执放在 LearnThenWatch-ImageGen 仓库。

| 内容 | KET | PET |
| --- | --- | --- |
| 配图决定 | `tools/course_illustrations/ket/tasks.tsv` | `tools/course_illustrations/pet/tasks.tsv` |
| 生成配方 | `tools/course_illustrations/ket/recipe.json` | `tools/course_illustrations/pet/recipe.json` |
| 导出的生成任务 | `build/course-illustrations/ket/jobs.json` | `build/course-illustrations/pet/jobs.json` |
| ImageGen 候选图和回执 | `output/ket/{images,receipts}/` | `output/pet/{images,receipts}/` |
| 审核映射 | `tools/course_illustrations/ket/approved.tsv` | `tools/course_illustrations/pet/approved.tsv` |
| 审核后的随包图片 | `app/src/main/assets/illustrations/generated/ket/<image_id>.webp` | `app/src/main/assets/illustrations/generated/pet/<image_id>.webp` |

随包图片放在 `image_id` 前缀指定的课程目录。共享图片保留同一个 ID 和一份随包文件。例如 PET 词条可在 PET 的审核表中使用 `ket_000c285457fc`，对应图片仍在 `generated/ket/`。共享图片的目标词义、画面描述、配方和文件哈希应一致。课程分别审核自己的词条。

## 配图决定

清单使用 UTF-8、制表符分隔，首行为表头，按 `item_id` 排序。每行对应当前课程表的一条记录。

| 字段 | 含义 |
| --- | --- |
| `item_id` | 课程表中的 `id`，前缀与清单所属课程一致。 |
| `word`、`meaning` | 当前课程表中的单词和完整释义。 |
| `action` | `generate` 生成候选图，`reuse` 继续使用已审核的词光插画，`skip` 使用文字或例句。 |
| `image_id` | `generate` 的稳定图片 ID，前缀标识成品所在课程。默认用词条的 `item_id`，共享图沿用已有 ID。 |
| `sense`、`scene` | `generate` 的具体中文词义和英文画面描述。 |
| `criterion` | `generate` 的验收条件，或 `skip` 的理由。`reuse` 留空。 |

每张图突出一个词义，主体轮廓和动作线索要适合在电视上辨认。两门课的当前配方均为 FLUX.2 Klein 4B、8-bit、4 步、seed 42，输出 512 × 512 的静态不透明 WebP。正式生成使用配方记录的权重修订和完整提示词后缀。

## 生成

在 App 仓库导出需要的课程。将 `ket` 换成 `pet` 即可导出 PET。

```sh
python3 tools/course_illustrations.py --course ket --export-jobs
```

在 ImageGen 仓库生成。可用 `--limit 3` 先出前三张，用 `--only IMAGE_ID --force` 重做单张。

```sh
HF_HOME="$PWD/.hf-cache" .venv/bin/python generate.py --course ket \
  --manifest ../LearnThenWatch/build/course-illustrations/ket/jobs.json
```

首次可直接运行 `.venv/bin/python generate.py --course ket`，读取对应的 `tasks.tsv` 和 `recipe.json`。默认输出目录下，工具会在输入指纹、文件哈希、格式和尺寸均匹配时复用另一课程的候选图。

导出格式为 `schema_version: 1` 和 `jobs` 数组。每条包含 `image_id`、`item_ids`、`sense`、`scene`、`criterion`、`recipe` 和 `input_sha256`。输入指纹对 `image_id`、`sense`、`scene` 和完整配方的紧凑排序 JSON 计算 SHA-256，使用 UTF-8 并保留 Unicode。修改验收条件后复审已有图片，修改画面或配方后生成新候选图。

## 审核与随包发布

已随包接入的首批 2,022 张生成插画按任务表批量写入 `approved.tsv`，并完成文件和映射校验。这批图片尚未逐张人工核对画面与目标词义。

1. 按 `criterion` 在电视观看距离审核候选图。通过后，把 WebP 放到上表所示的 App 资源目录。
2. 为通过审核的词条填写对应课程 `approved.tsv`。列依次为 `item_id`、`image_id`、`input_sha256`、`sha256`。后两项来自生成回执。
3. 在 App 仓库预览并应用该课程的映射，再校验随包课程。命令同步更新课程表、插画来源记录和覆盖统计。

```sh
python3 tools/course_illustrations.py --course ket
python3 tools/course_illustrations.py --course ket --apply
python3 tools/validate_curriculum.py
```

课程表的 `illustration` 字段使用相对于 assets 的路径，例如 `illustrations/generated/ket/ket_000c285457fc.webp`。词光插画放在 `illustrations/word-atlas/`，沿用 `tools/illustrations.tsv` 和原有授权记录。`skip` 条目发布时图片路径留空。课程校验要求随包 WebP 均被词条引用。
