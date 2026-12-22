#!/usr/bin/env python3
# 把 rime-ice base.dict.yaml + 8105.dict.yaml 转成紧凑词库 dict.txt
# 输出格式: 词 \t 全拼(无空格) \t 声母串 \t 权重
import re, sys
from collections import defaultdict

best = {}  # (word, pinyin_nospace) -> (weight, initials)

def add(word, pinyin_spaced, weight):
    if not word or len(word) > 5:
        return
    if not re.fullmatch(r'[a-z ]+', pinyin_spaced or ''):
        return
    sylls = pinyin_spaced.split()
    if len(sylls) != len(word):
        return
    full = ''.join(sylls)
    initials = ''.join(s[0] for s in sylls)
    key = (word, full)
    if key not in best or weight > best[key][0]:
        best[key] = (weight, initials)

def parse(path, default_weight=1):
    started = False
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.rstrip('\n')
            if line.strip() == '...':
                started = True
                continue
            if not started or not line or line.startswith('#'):
                continue
            parts = line.split('\t')
            if len(parts) < 2:
                continue
            w = 0
            if len(parts) >= 3:
                try:
                    w = int(parts[2])
                except ValueError:
                    w = 0
            add(parts[0], parts[1], max(w, default_weight))

parse('/tmp/base.dict.yaml')
parse('/tmp/8105.dict.yaml')

# 单字全保留; 多字按权重截断
singles = {k: v for k, v in best.items() if len(k[0]) == 1}
multis = {k: v for k, v in best.items() if len(k[0]) > 1}
print('total parsed:', len(best), 'singles:', len(singles), 'multis:', len(multis), file=sys.stderr)

LIMIT = 125000
top_multis = dict(sorted(multis.items(), key=lambda kv: -kv[1][0])[:LIMIT])
out = dict(singles)
out.update(top_multis)

rows = sorted(out.items(), key=lambda kv: -kv[1][0])
with open('/home/hatch/workspace/PinyinIme/app/src/main/assets/dict.txt', 'w', encoding='utf-8') as f:
    for (word, full), (weight, initials) in rows:
        f.write(f"{word}\t{full}\t{initials}\t{weight}\n")
print('written:', len(rows), file=sys.stderr)
