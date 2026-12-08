# VocalLab 语料导入格式说明

把你在其他软件里收集的句子，按下面的 JSON 格式整理成一个 `.json` 文件，就能在 VocalLab 里导入，导入后归入「导入语料」分组，和内置教材一样练跟读、评分、磨耳朵。

## 文件格式

- UTF-8 编码的 JSON 文件
- 顶层是一个数组：`[ {句子1}, {句子2}, ... ]`（也兼容 `{"phrases": [...]}` 的写法）
- 每个句子是一个对象，字段如下

## 字段表

| 字段 | 必填 | 说明 |
|---|---|---|
| `englishText` | ✅ | 英文原句。这是唯一标识：与已有句子英文完全相同的会被判重跳过 |
| `chineseMeaning` | ✅ | 整句中文翻译 |
| `titleZh` | ✅ | 中文小标题（几个字，在列表里认句用，如「跟老板汇报进度」） |
| `id` | 可选 | 英文短标识（如 `my_001`）；不填自动生成，填了重复会跳过 |
| `level` | 可选 | 不填进「导入语料」组；也可填 `DAILY` / `WORK` / `IELTS` / `ANCHOR` 归入已有分组 |
| `ipaUs` | 可选 | 美式音标（整句）；不填则卡片不显示音标 |
| `ipaUk` | 可选 | 英式音标；可与 ipaUs 填一样 |
| `focusHintZh` | 可选 | 一句中文发音提示（重音、连读、易错音），不填留空 |
| `chunks` | 可选 | 意群拆分数组：字符串数组，按顺序用空格拼起来必须与 `englishText` **完全一致**（含标点）；不填则整句作一块，流利度专练的断句效果会弱一些 |

## 最小示例（只有必填字段也能导）

```json
[
  {
    "titleZh": "汇报进度",
    "englishText": "I have finished the first draft, and I am reviewing it now.",
    "chineseMeaning": "我已经完成了初稿，正在检查。"
  }
]
```

## 完整示例（带音标、提示和意群）

```json
[
  {
    "id": "my_001",
    "titleZh": "汇报进度",
    "englishText": "I have finished the first draft, and I am reviewing it now.",
    "chineseMeaning": "我已经完成了初稿，正在检查。",
    "ipaUs": "/aɪ həv ˈfɪnɪʃt ðə fɝst dræft ənd aɪ əm rɪˈvjuɪŋ ɪt naʊ/",
    "ipaUk": "/aɪ həv ˈfɪnɪʃt ðə fɜːst drɑːft ənd aɪ əm rɪˈvjuɪŋ ɪt naʊ/",
    "focusHintZh": "注意 finished 的 -ed 读 /t/，first draft 连读时 t 可弱化。",
    "chunks": ["I have finished", "the first draft,", "and I am reviewing it now."]
  }
]
```

## 导入行为

- 导入前有预览：显示将导入 N 条、跳过 M 条及每条跳过原因（重复/缺字段），确认后才入库
- 导入的句子存在本地，可在句子库里单条删除；内置教材不可删
- 重复判定只看 `englishText`（忽略首尾空格）

## 给其他 AI 工具用的转换提示词

把你的原始语料和下面这段一起发给任何 AI 工具，它会直接产出可导入的 JSON：

> 请把我给你的英文学习语料转换成一个 JSON 数组，每条包含：titleZh（中文小标题，10 字以内）、englishText（英文原句，原样保留）、chineseMeaning（整句中文翻译）、ipaUs（整句美式音标）、focusHintZh（一句中文发音提示，只讲最值得注意的一处）、chunks（意群拆分数组，按顺序用空格拼接后必须与 englishText 完全一致，含标点）。只输出 JSON 代码块，不要任何解释文字。语料如下：
