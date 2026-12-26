#!/usr/bin/env python3
"""
校验 @Invoker("method") 指向的方法确实定义在 @Mixin 目标类上。
编译期查不出这类错误，但把父类方法挂到子类 mixin 会让游戏启动直接崩溃
（InvalidAccessorException: No candidates were found matching ...）。

数据源为 Fabric Loom 生成的 tiny v2 映射；找不到映射文件时跳过（不误伤 CI）。
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, "..", "src", "main", "java", "cn", "dsfpaper", "client", "mixin")


def parse_mixins():
    result = []
    for path in sorted(glob.glob(os.path.join(SRC, "*.java"))):
        text = open(path, encoding="utf-8").read()
        m = re.search(r"@Mixin\(([\w.$]+)\.class\)", text)
        if not m:
            continue
        target = m.group(1)
        imports = {f.rsplit(".", 1)[-1]: f
                   for f in re.findall(r"import\s+([\w.]+);", text)}
        invokers = re.findall(r'@Invoker\("([\w$]+)"\)', text)
        if not invokers:
            continue
        result.append((os.path.basename(path), target, imports, invokers))
    return result


def resolve(target, imports):
    """把 Display.TextDisplay 之类解析成 net/minecraft/.../Display$TextDisplay"""
    head, _, rest = target.partition(".")
    base = imports.get(head)
    if not base:
        return None
    return (base + ("$" + rest if rest else "")).replace(".", "/")


def find_tiny():
    pats = [
        os.path.join(ROOT, "..", "**", "*.tiny"),
        os.path.join(ROOT, "..", ".gradle", "**", "*.tiny"),
        os.path.expanduser("~/.gradle/**/loom-cache/**/*.tiny"),
        os.path.expanduser("~/.gradle/caches/fabric-loom/**/*.tiny"),
    ]
    found = []
    for p in pats:
        found += glob.glob(p, recursive=True)
    return sorted(set(found))


def parse_tiny(path):
    """返回 {named_method: set(named_owner_class)}"""
    owners = {}
    cur = None
    with open(path, encoding="utf-8", errors="ignore") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.startswith("c\t"):
                cols = line.split("\t")
                cur = cols[-1].replace(".", "/")  # 最后一列通常为 named/official
            elif line.startswith("\tm\t") or line.startswith("m\t"):
                cols = line.strip().split("\t")
                if len(cols) >= 4 and cur:
                    owners.setdefault(cols[-1], set()).add(cur)
    return owners


def main():
    mixins = parse_mixins()
    tiny_files = find_tiny()
    if not tiny_files:
        print("[skip] 未找到 tiny 映射，跳过 Invoker 归属校验")
        return 0
    owners = {}
    for p in tiny_files:
        owners = parse_tiny(p)
        if owners:
            print("[info] 使用映射:", p)
            break
    if not owners:
        print("[skip] 映射文件无方法记录，跳过校验")
        return 0
    all_methods = [m for _, _, _, invs in mixins for m in invs]
    if not any(m in owners for m in all_methods):
        print("[skip] 映射列与源码命名不匹配（非 mojmap 列），跳过归属校验")
        return 0

    problems = []
    for name, target, imports, invokers in mixins:
        cls = resolve(target, imports)
        if cls is None:
            print("[warn] 无法解析目标类:", name, target)
            continue
        for method in invokers:
            found = owners.get(method)
            if found is None:
                problems.append(f"{name}: @Invoker(\"{method}\") 在映射中不存在")
            elif cls not in found:
                problems.append(
                    f"{name}: @Invoker(\"{method}\") 属于 {sorted(found)}，"
                    f"但 @Mixin 目标是 {cls}（应改用对应父类的 mixin 接口）"
                )
            else:
                print(f"[ok] {name}: {method} -> {cls}")
    if problems:
        print("\n[FAIL] Mixin Invoker 归属错误：", file=sys.stderr)
        for p in problems:
            print("  - " + p, file=sys.stderr)
        return 1
    print("[ok] 全部 Invoker 归属正确")
    return 0


if __name__ == "__main__":
    sys.exit(main())
