#!/usr/bin/env python3
"""词库前缀联想表：上屏「操」→ 作/控/场/纵（词库里以「操」开头的词，只给剩余部分）。

输入：rime-essay 的 essay.txt（`词<TAB>词频`，LGPL-3.0，明月拼音同源词频）。
输出：app/src/main/assets/engine-data/assoc/zh_prefix.tsv，`前缀<TAB>剩余<TAB>词频`，
按前缀分组、词频降序；同一前缀同一剩余只留最高词频。并更新 MANIFEST.json。
确定性：排序键固定，重跑字节稳定。词库更新后只需换 essay.txt 重跑本脚本。

essay.txt 是繁体，先用 OpenCC 的 TSPhrases/TSCharacters（Apache-2.0）转简体：
词组最长匹配，其余逐字映射；转换后同词取最高词频。

用法：scripts/build-association-prefix.py /path/to/essay.txt /path/to/OpenCC/data/dictionary
"""
import hashlib, json, os, re, sys

MIN_FREQ = 150      # 低于此词频的词多为生僻/噪声
MAX_PREFIX = 3      # 前缀 1-3 字（查询端取最长后缀 ≤4 字，4 字前缀的剩余基本是成语尾，收益低）
MAX_REST = 4        # 剩余 1-4 字
TOP_K = 8           # 每个前缀保留的剩余数
CJK = re.compile(r'^[一-鿿]+$')

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
out_rel = 'assoc/zh_prefix.tsv'
out_path = os.path.join(root, 'app/src/main/assets/engine-data', out_rel)

def load_dict(name):
    table = {}
    for line in open(os.path.join(sys.argv[2], name), encoding='utf-8'):
        key, _, vals = line.rstrip('\n').partition('\t')
        if key and vals:
            table[key] = vals.split(' ')[0]
    return table

phrases = load_dict('TSPhrases.txt')
chars = load_dict('TSCharacters.txt')
max_phrase = max(map(len, phrases))

def to_simplified(text):
    out, i = [], 0
    while i < len(text):
        for n in range(min(max_phrase, len(text) - i), 1, -1):
            hit = phrases.get(text[i:i + n])
            if hit is not None:
                out.append(hit)
                i += n
                break
        else:
            out.append(chars.get(text[i], text[i]))
            i += 1
    return ''.join(out)

words = {}
for line in open(sys.argv[1], encoding='utf-8'):
    word, _, freq = line.rstrip('\n').partition('\t')
    if not freq.isdigit() or int(freq) < MIN_FREQ or len(word) < 2 or not CJK.match(word):
        continue
    simp = to_simplified(word)
    words[simp] = max(words.get(simp, 0), int(freq))

best = {}
for word, f in words.items():
    for k in range(1, min(MAX_PREFIX, len(word) - 1) + 1):
        rest = word[k:]
        if len(rest) > MAX_REST:
            continue
        key = (word[:k], rest)
        if best.get(key, 0) < f:
            best[key] = f

groups = {}
for (p, r), f in best.items():
    groups.setdefault(p, []).append((r, f))
lines = []
for p in sorted(groups):
    items = sorted(groups[p], key=lambda x: (-x[1], x[0]))[:TOP_K]
    for r, f in items:
        lines.append(f'{p}\t{r}\t{f}\n')
data = ''.join(lines).encode('utf-8')
os.makedirs(os.path.dirname(out_path), exist_ok=True)
open(out_path, 'wb').write(data)

mp = os.path.join(root, 'app/src/main/assets/engine-data/MANIFEST.json')
m = json.load(open(mp, encoding='utf-8'))
m['files'][out_rel] = {'bytes': len(data), 'sha256': hashlib.sha256(data).hexdigest()}
m['files'] = dict(sorted(m['files'].items()))
open(mp, 'w', encoding='utf-8').write(json.dumps(m, ensure_ascii=False, indent=2) + '\n')
print(f'{len(groups)} prefixes, {len(lines)} rows, {len(data)} bytes')
