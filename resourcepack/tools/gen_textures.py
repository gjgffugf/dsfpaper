#!/usr/bin/env python3
"""生成 DsfPaper 资源包贴图与模型定义（可重复运行）。"""
import json
import pathlib

from PIL import Image, ImageDraw

ROOT = pathlib.Path(__file__).resolve().parents[1]
MODEL_DIR = ROOT / "assets" / "dsfpaper" / "models" / "item"
TEX_DIR = ROOT / "assets" / "dsfpaper" / "textures" / "item"
MODEL_DIR.mkdir(parents=True, exist_ok=True)
TEX_DIR.mkdir(parents=True, exist_ok=True)

GOLD = (242, 209, 107, 255)
EDGE = (150, 105, 30, 255)
RED = (178, 34, 34, 255)
BLUE = (40, 90, 190, 255)


def model(name):
    (MODEL_DIR / f"{name}.json").write_text(
        json.dumps({"parent": "minecraft:item/generated",
                    "textures": {"layer0": f"dsfpaper:item/{name}"}}, indent=2) + "\n",
        encoding="utf-8")


def paper(name, accent):
    im = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rectangle([1, 1, 14, 14], fill=GOLD)
    d.rectangle([1, 1, 14, 14], outline=EDGE)
    d.line([8, 3, 8, 13], fill=accent, width=1)
    d.line([4, 6, 12, 6], fill=accent, width=1)
    d.line([5, 9, 11, 9], fill=accent, width=1)
    d.line([6, 12, 10, 12], fill=accent, width=1)
    d.line([5, 4, 11, 11], fill=accent, width=1)
    im.save(TEX_DIR / f"{name}.png")
    model(name)


def long_talisman():
    im = Image.new("RGBA", (16, 32), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rectangle([3, 1, 12, 30], fill=GOLD)
    d.rectangle([3, 1, 12, 30], outline=EDGE)
    for y in (5, 11, 17, 23):
        d.line([5, y, 10, y], fill=RED, width=1)
    d.line([8, 3, 8, 28], fill=RED, width=1)
    d.line([5, 8, 11, 14], fill=RED, width=1)
    d.line([11, 8, 5, 14], fill=RED, width=1)
    im.save(TEX_DIR / "long_talisman.png")
    model("long_talisman")


def arrow():
    im = Image.new("RGBA", (32, 32), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    gold = (255, 205, 60, 255)
    dark = (120, 80, 10, 255)
    # 向下的箭头
    d.polygon([(6, 12), (26, 12), (26, 18), (16, 29), (6, 18)], fill=gold, outline=dark)
    d.rectangle([13, 3, 19, 12], fill=gold, outline=dark)
    d.line([16, 4, 16, 27], fill=dark, width=1)
    im.save(TEX_DIR / "track_arrow.png")
    model("track_arrow")


paper("stun_talisman", RED)
paper("track_talisman", BLUE)
long_talisman()
arrow()
print("已生成 4 张贴图与 4 个模型定义")
