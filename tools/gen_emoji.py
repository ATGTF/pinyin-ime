# -*- coding: utf-8 -*-
"""从 Unicode 官方 emoji-test.txt 生成 assets/emoji.txt:
按官方分组映射中文分类,只收 fully-qualified;人物组去掉肤色变体(只留基础款,跟 Gboard 一样肤色靠长按的思路);
Component 组(肤色/发型组件)整组跳过。输出格式:@分类名 换行 每行一个 emoji。"""
import re, sys

GROUP_MAP = [
    ("Smileys & Emotion", "表情"),
    ("People & Body", "人物"),
    ("Animals & Nature", "动物"),
    ("Food & Drink", "美食"),
    ("Travel & Places", "旅行"),
    ("Activities", "活动"),
    ("Objects", "物品"),
    ("Symbols", "符号"),
    ("Flags", "旗帜"),
]
SKIN = {"1F3FB", "1F3FC", "1F3FD", "1F3FE", "1F3FF"}

cats = {zh: [] for _, zh in GROUP_MAP}
cur = None
for line in open("/tmp/emoji-test.txt", encoding="utf-8"):
    m = re.match(r"# group: (.+)", line)
    if m:
        g = m.group(1).strip()
        cur = dict(GROUP_MAP).get(g)  # Component 不在映射里 -> None 跳过
        continue
    if cur is None or "; fully-qualified" not in line:
        continue
    cps = line.split(";")[0].strip().split()
    if cur == "人物" and any(c in SKIN for c in cps):
        continue
    cats[cur].append("".join(chr(int(c, 16)) for c in cps))

total = 0
with open("app/src/main/assets/emoji.txt", "w", encoding="utf-8") as f:
    for _, zh in GROUP_MAP:
        items = cats[zh]
        total += len(items)
        f.write("@" + zh + "\n")
        for e in items:
            f.write(e + "\n")
        print(zh, len(items))
print("TOTAL", total)
