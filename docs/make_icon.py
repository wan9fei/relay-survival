"""生成接力生存模组图标（128x128 PNG）。

用法（在仓库根目录执行）：

    python -m pip install Pillow
    python docs/make_icon.py

输出会覆盖 src/main/resources/assets/relay_survival/icon.png。
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[1]
OUT = REPO_ROOT / "src" / "main" / "resources" / "assets" / "relay_survival" / "icon.png"

SIZE = 128
img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
d = ImageDraw.Draw(img)

# 圆角底板
d.rounded_rectangle([2, 2, SIZE - 3, SIZE - 3], radius=18, fill=(28, 30, 40, 255),
                    outline=(255, 210, 74, 255), width=3)

# 接力棒（两根斜棒交接）
d.line([(26, 92), (58, 60)], fill=(240, 240, 240, 255), width=9)
d.line([(70, 68), (102, 36)], fill=(120, 220, 255, 255), width=9)
d.ellipse([56, 58, 74, 76], outline=(255, 210, 74, 255), width=5)

# 计时环
d.arc([16, 16, 112, 112], start=200, end=340, fill=(255, 210, 74, 255), width=4)

# 文字
try:
    font = ImageFont.truetype("arialbd.ttf", 34)
except OSError:
    font = ImageFont.load_default()
text = "10:00"
bbox = d.textbbox((0, 0), text, font=font)
w = bbox[2] - bbox[0]
d.text(((SIZE - w) / 2 - bbox[0], 78), text, font=font, fill=(255, 235, 150, 255))

OUT.parent.mkdir(parents=True, exist_ok=True)
img.save(OUT)
print("saved", OUT)
