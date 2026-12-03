#!/usr/bin/env python3
"""M9: lists the resources :talk defines (type name), parsed from talk/src/main/res."""
import os, re, sys
import xml.etree.ElementTree as ET

VALUE_TAGS = {
    "string": "string", "plurals": "plurals", "string-array": "array", "integer-array": "array",
    "array": "array", "color": "color", "dimen": "dimen", "bool": "bool", "integer": "integer",
    "style": "style", "attr": "attr", "drawable": "drawable", "font": "font", "fraction": "fraction",
}
FILE_DIRS = {"drawable", "layout", "menu", "xml", "raw", "anim", "animator", "mipmap", "font",
             "interpolator", "navigation", "transition", "color"}


def defined(res_dir):
    out = set()
    for d in sorted(os.listdir(res_dir)):
        full = os.path.join(res_dir, d)
        if not os.path.isdir(full):
            continue
        base = d.split("-")[0]
        for f in sorted(os.listdir(full)):
            path = os.path.join(full, f)
            if base == "values" and f.endswith(".xml"):
                root = ET.parse(path).getroot()
                for el in root:
                    name = el.get("name")
                    if el.tag == "declare-styleable":
                        for a in el:
                            if a.get("name") and not a.get("name").startswith("android:"):
                                # an <attr> inside styleable with a format defines the attr
                                if a.get("format") or len(a):
                                    out.add(("attr", a.get("name")))
                        out.add(("styleable", name))
                    elif el.tag == "item" and name and el.get("type"):
                        out.add((el.get("type"), name))
                    elif el.tag in VALUE_TAGS and name:
                        out.add((VALUE_TAGS[el.tag], name))
            elif base in FILE_DIRS and not f.startswith("."):
                out.add((base, f.split(".")[0]))
    return out


if __name__ == "__main__":
    for t, n in sorted(defined(sys.argv[1])):
        print(t, n)
