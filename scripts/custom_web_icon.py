"""Generate launcher and adaptive Android assets from a square PNG."""
from pathlib import Path
import sys
from PIL import Image, ImageOps

source, res = map(Path, sys.argv[1:])
Image.MAX_IMAGE_PIXELS = 2048 ** 2
if source.stat().st_size > 5 * 1024 ** 2:
    raise SystemExit('Icon PNG must be no larger than 5 MiB.')
with Image.open(source, formats=['PNG']) as image:
    if image.width != image.height or not 1 <= image.width <= 2048:
        raise SystemExit('The app icon must be a square PNG, up to 2048 × 2048.')
    if getattr(image, 'is_animated', False):
        raise SystemExit('The app icon must be a still PNG.')
    art = ImageOps.exif_transpose(image).convert('RGBA')
for density, legacy, adaptive in [('mdpi',48,108), ('hdpi',72,162), ('xhdpi',96,216),
                                  ('xxhdpi',144,324), ('xxxhdpi',192,432)]:
    dest = res / ('mipmap-' + density)
    dest.mkdir(exist_ok=True, parents=True)
    art.resize((legacy,legacy), Image.Resampling.LANCZOS).save(dest / 'ic_launcher.png')
    canvas = Image.new('RGBA', (adaptive,adaptive))
    inset = round(adaptive * .59)
    offset = (adaptive - inset) // 2
    canvas.paste(art.resize((inset,inset), Image.Resampling.LANCZOS), (offset,offset))
    canvas.save(dest / 'ic_launcher_foreground.png')
xml = res / 'mipmap-anydpi-v26'
xml.mkdir(exist_ok=True)
(xml / 'ic_launcher.xml').write_text('''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@android:color/white"/>
    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
</adaptive-icon>
''', encoding='utf-8')
