#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成笔画表（小鹤形码用）：android/engine/src/main/resources/ime/strokes.txt

用法：
    1) 下载 makemeahanzi 笔顺数据到 tools/data/graphics.txt
       curl -L -o tools/data/graphics.txt https://raw.githubusercontent.com/skishore/makemeahanzi/master/graphics.txt
    2) python tools/gen_strokes.py

输出：每个字「第一笔」和「最后一笔」的类型。
类型五选一：一（横） 丨（竖） 丿（撇） 丶（点/捺） 乙（折）。

数据源：makemeahanzi (https://github.com/skishore/makemeahanzi)，
笔顺取自其 medians（每笔的中线折线），许可证见仓库。

规则：
    - 中线有明显的转折（首段与末段夹角 > 55°）→ 折
    - 短笔（< 90 单位）→ 点
    - 水平 / 垂直 → 横 / 竖
    - 其它按方向：左下 = 撇，右下 = 点（捺）
"""

import io
import json
import math
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
IMES = os.path.join(ROOT, "android", "engine", "src", "main", "resources", "ime")
GRAPHICS = os.path.join(ROOT, "tools", "data", "graphics.txt")
OUT = os.path.join(IMES, "strokes.txt")

H = "一"
S = "丨"
P = "丿"
D = "丶"
Z = "乙"


def _v(a, b):
    return (b[0] - a[0], b[1] - a[1])


def _len(v):
    return math.hypot(v[0], v[1])


def _angle(v1, v2):
    n1, n2 = _len(v1), _len(v2)
    if n1 < 1e-6 or n2 < 1e-6:
        return 0.0
    cos = (v1[0] * v2[0] + v1[1] * v2[1]) / (n1 * n2)
    cos = max(-1.0, min(1.0, cos))
    return math.degrees(math.acos(cos))


def _near_h(v):
    # 判「横」用的阈值比方向分类更严：短段稍微歪一点不算横，
    # 否则撇的收笔会被当成横，整笔被判成「折」（「斧」的首笔就被这么坑过）。
    return _len(v) > 1 and abs(v[1]) <= 0.25 * _len(v)


def _near_v(v):
    return _len(v) > 1 and abs(v[0]) <= 0.25 * _len(v)


def _max_turn(points):
    """median 上相邻两段的**最大单点转折角**（度）。"""
    best = 0.0
    for i in range(1, len(points) - 1):
        v1 = _v(points[i - 1], points[i])
        v2 = _v(points[i], points[i + 1])
        if _len(v1) < 30 or _len(v2) < 30:
            continue
        best = max(best, _angle(v1, v2))
    return best


def classify(points):
    """一笔的 median → 类型字符。"""
    if not points or len(points) < 2:
        return Z
    p0, pn = points[0], points[-1]
    full = _v(p0, pn)
    L = _len(full)
    if L < 1:
        return D
    dx, dy = full
    # 首段 / 末段方向：折笔的特征是「先横再竖」或「先竖再横」。
    # 要求两段都占整笔的 1/5 以上：否则撇的起笔 / 收笔那种短促的
    # 小拐弯会被误当成折（「斧」的第一笔就是撇，被这条误判成折过）。
    q = max(1, len(points) // 4)
    head = _v(points[0], points[q])
    tail = _v(points[-q - 1], points[-1])
    if (L > 100 and _len(head) >= 0.22 * L and _len(tail) >= 0.22 * L and
            ((_near_h(head) and _near_v(tail)) or
             (_near_v(head) and _near_h(tail)))):
        return Z
    # 竖：整笔的横向偏移很小。
    # 以前还要求「不弯」（最大转折 < 55°），但采样点少的竖（比如「斤」的
    # 最后一竖只有 3 个点）转折角会算得很大，于是把「斧」的末笔判成了点。
    if abs(dx) <= 0.30 * L:
        return S
    # 横
    if abs(dy) <= 0.35 * L:
        return H
    # 很短的笔 → 点
    if L < 90:
        return D
    # 方向（makemeahanzi 的 y 轴向上，视觉左下 = image dx<0, dy<0）
    if dy < 0:
        return P if dx < 0 else D
    # 视觉向上（提、钩）→ 折
    return Z


def load_cnchar():
    """cnchar-order 导出的人工校对笔顺：字 -> (首笔, 末笔, 完整笔形序列)。"""
    path = os.path.join(ROOT, "tools", "data", "cnchar_strokes.json")
    if not os.path.exists(path):
        return {}
    import json
    raw = json.load(io.open(path, encoding="utf-8"))
    out = {}
    for ch, v in raw.items():
        if len(ch) != 1:
            continue
        if len(v) >= 3:
            out[ch] = (v[0], v[1], v[2])
        elif len(v) == 2:
            out[ch] = (v[0], v[1], v[0] + v[1])
    return out


def main():
    char_strokes = {}
    with io.open(GRAPHICS, encoding="utf-8") as f:
        for line in f:
            try:
                d = json.loads(line)
            except Exception:
                continue
            ch = d.get("character")
            medians = d.get("medians") or []
            if not ch or len(ch) != 1 or not medians:
                continue
            # 兜底也保留**完整序列**（每笔都分类），这样宽松匹配才能用上
            seq = "".join(classify(m) for m in medians)
            char_strokes[ch] = seq

    # 只保留字表里有的字（控制体积，班里的生僻扩展字大多没有笔顺）
    needed = set()
    for line in io.open(os.path.join(IMES, "chars.txt"), encoding="utf-8"):
        if line.startswith("#"):
            continue
        p = line.rstrip("\n").split("\t")
        if len(p) < 2:
            continue
        for raw in p[1].split(","):
            ch = raw.split(":")[0]
            if len(ch) == 1:
                needed.add(ch)

    # **常用字以 cnchar 的人工校对笔顺为准**；
    # 它没收的生僻字才退回 makemeahanzi 的启发式（这部分可能有误差）。
    cn = load_cnchar()
    rows = []
    from_cn = from_auto = 0
    for ch in sorted(needed):
        if ch in cn:
            rows.append((ch, cn[ch]))
            from_cn += 1
        elif ch in char_strokes:
            seq = char_strokes[ch]
            rows.append((ch, (seq[0], seq[-1], seq)))
            from_auto += 1
    with io.open(OUT, "w", encoding="utf-8") as f:
        f.write("# 笔画表（自动生成，勿手改）：字<TAB>首笔<TAB>末笔<TAB>完整笔形序列\n")
        f.write("# 类型：一 横 / 丨 竖 / 丿 撇 / 丶 点捺 / 乙 折。\n")
        f.write("# 序列用来放宽匹配（用户笔顺习惯不同，不能只认标准首末）。\n")
        f.write("# 来源：cnchar-order（人工校对，常用字）+ makemeahanzi（生僻字兜底）。\n")
        for ch, (a, b, seq) in rows:
            f.write(ch + "\t" + a + "\t" + b + "\t" + seq + "\n")
    print("字表", len(needed), "有笔顺", len(rows),
          "cnchar", from_cn, "自动", from_auto)


if __name__ == "__main__":
    main()
