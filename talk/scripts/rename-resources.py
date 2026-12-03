#!/usr/bin/env python3
"""
M9: gives the :talk resources that have the same name as one of the app's (or the app's libraries')
resources the prefix "talk_", because in the final APK the app wins over a library for an equal name.

Why not ids: an id is only a name for an int, the same name in two modules is harmless.

Input:  talk/scripts/app-resource-names.txt  ("type name" per line, no ids). Regenerate it with
        aapt2 dump resources <app-m9box-debug.apk> | sed -E 's/^ *resource 0x[0-9a-f]+ ([a-z+]+)\\/([^ ]+).*/\\1 \\2/'
        from an APK built WITHOUT :talk (so it only holds what the app and its libraries define).
Output: edits talk/src/main in place (res files, res contents, kotlin/java R.* references, binding classes).
Safe to run again: a renamed resource no longer collides.

Usage: talk/scripts/rename-resources.py
"""
import os, re, sys
sys.path.insert(0, os.path.dirname(__file__))
from talk_resources import defined

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MAIN = os.path.join(ROOT, "src", "main")
RES = os.path.join(MAIN, "res")
PREFIX = "talk_"

app = set()
for line in open(os.path.join(os.path.dirname(__file__), "app-resource-names.txt")):
    line = line.strip()
    if line:
        t, n = line.split(" ", 1)
        app.add((t, n))

mine = defined(RES)
collide = {(t, n) for (t, n) in mine if t != "id" and (t, n) in app}

# a style "A.B" has the implicit parent "A": when A moves, A.B must follow
styles = {n for (t, n) in mine if t == "style"}
changed = True
while changed:
    changed = False
    for s in styles:
        if ("style", s) not in collide and "." in s:
            parent = s.rsplit(".", 1)[0]
            if ("style", parent) in collide:
                collide.add(("style", s))
                changed = True

if not collide:
    print("nothing to rename")
    sys.exit(0)

by_type = {}
for t, n in collide:
    by_type.setdefault(t, set()).add(n)

# XML tag -> R type
TAG_TYPE = {"string": "string", "plurals": "plurals", "string-array": "array", "integer-array": "array",
            "array": "array", "color": "color", "dimen": "dimen", "bool": "bool", "integer": "integer",
            "style": "style", "drawable": "drawable", "font": "font", "fraction": "fraction", "attr": "attr"}


def alt(names):
    return "|".join(re.escape(n) for n in sorted(names, key=len, reverse=True))


# 1) rename files of file-based types
FILE_TYPES = {"drawable", "layout", "menu", "xml", "raw", "anim", "animator", "mipmap", "font",
              "interpolator", "color"}
renamed_layouts = []
for d in sorted(os.listdir(RES)):
    base = d.split("-")[0]
    full = os.path.join(RES, d)
    if base not in FILE_TYPES or not os.path.isdir(full):
        continue
    for f in sorted(os.listdir(full)):
        stem, _, ext = f.partition(".")
        if stem in by_type.get(base, ()):
            os.rename(os.path.join(full, f), os.path.join(full, PREFIX + f))
            if base == "layout":
                renamed_layouts.append(stem)


def camel(stem):
    return "".join(p[:1].upper() + p[1:] for p in stem.split("_"))


# 2) rewrite contents
xml_ref = {t: re.compile(r"@" + t + r"/(" + alt(ns) + r")(?![\w.])") for t, ns in by_type.items()}
parent_attr = re.compile(r'(parent=")(' + alt(by_type.get("style", {"\0"})) + r')(")')
style_def = re.compile(r'(<style\s+name=")(' + alt(by_type.get("style", {"\0"})) + r')(")')
val_def = {}
for tag, t in TAG_TYPE.items():
    if t in by_type and t != "style":
        val_def[tag] = re.compile(r"(<" + re.escape(tag) + r'\s+name=")(' + alt(by_type[t]) + r')(")')
item_def = re.compile(r'(<item\s+name=")([^"]+)("\s+type=")([a-z]+)(")')
code_ref = {t: re.compile(r"(?<!android\.)\bR\." + t + r"\.(" + alt({n.replace('.', '_') for n in ns}) + r")(?![\w])")
            for t, ns in by_type.items()}
binding = None
if renamed_layouts:
    binding = re.compile(r"\b(" + alt({camel(s) + "Binding" for s in renamed_layouts}) + r")\b")

n_files = 0
for dp, _, fs in os.walk(MAIN):
    for f in fs:
        if not f.endswith((".xml", ".kt", ".java")):
            continue
        p = os.path.join(dp, f)
        src = open(p, encoding="utf-8").read()
        s = src
        if f.endswith(".xml"):
            for t, rx in xml_ref.items():
                s = rx.sub(lambda m, t=t: "@%s/%s%s" % (t, PREFIX, m.group(1)), s)
            s = parent_attr.sub(lambda m: m.group(1) + PREFIX + m.group(2) + m.group(3), s)
            s = style_def.sub(lambda m: m.group(1) + PREFIX + m.group(2) + m.group(3), s)
            for rx in val_def.values():
                s = rx.sub(lambda m: m.group(1) + PREFIX + m.group(2) + m.group(3), s)
            def item(m):
                t, n = m.group(4), m.group(2)
                if n in by_type.get(t, ()):
                    return m.group(1) + PREFIX + n + m.group(3) + t + m.group(5)
                return m.group(0)
            s = item_def.sub(item, s)
        else:
            for t, rx in code_ref.items():
                s = rx.sub(lambda m, t=t: "R.%s.%s%s" % (t, PREFIX, m.group(1)), s)
            if binding:
                s = binding.sub(lambda m: "Talk" + m.group(1), s)
        if s != src:
            open(p, "w", encoding="utf-8").write(s)
            n_files += 1

print("renamed %d resources, rewrote %d files" % (len(collide), n_files))
for t in sorted(by_type):
    print("  %-9s %d" % (t, len(by_type[t])))
