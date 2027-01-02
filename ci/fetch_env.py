"""صور 360 للبيئات من Poly Haven (ملكية عامة CC0). تنحط داخل التطبيق وقت البناء."""
import io, os, urllib.request

OUT = "app/src/main/assets/env"
CANDIDATES = {
    "campfire": ["moonless_golf", "rogland_clear_night", "dikhololo_night", "satara_night", "kloppenheim_02"],
    "desert":   ["goegap", "the_sky_is_on_fire", "qwantani_dusk_2", "kiara_1_dawn", "syferfontein_18d_clear"],
    "snow":     ["snowy_forest_path_01", "snowy_park_01", "snow_field", "winter_evening", "snowy_hillside"],
    "forest":   ["forest_slope", "hochsal_forest", "lilienstein", "forest_grove", "sunny_forest"],
    "fog":      ["misty_pines", "mossy_forest", "rainforest_trail", "foggy_forest", "kloofendal_overcast"],
}
os.makedirs(OUT, exist_ok=True)

def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "fadaa-vr-build/1.0"})
    return urllib.request.urlopen(req, timeout=180).read()

def from_jpg(data, dst):
    from PIL import Image
    Image.MAX_IMAGE_PIXELS = None
    im = Image.open(io.BytesIO(data))
    im.draft("RGB", (4096, 2048))
    im = im.convert("RGB").resize((4096, 2048), Image.LANCZOS)
    im.save(dst, quality=86, optimize=True)

def from_hdr(data, dst):
    import cv2, numpy as np
    tmp = "/tmp/env.hdr"
    open(tmp, "wb").write(data)
    img = cv2.imread(tmp, cv2.IMREAD_ANYDEPTH | cv2.IMREAD_COLOR).astype(np.float32)
    lum = 0.2126 * img[..., 2] + 0.7152 * img[..., 1] + 0.0722 * img[..., 0]
    img *= 0.18 / max(float(np.median(lum)), 1e-4)
    img = img / (1.0 + img)
    img = np.clip(np.power(img, 1 / 2.2) * 255.0, 0, 255).astype(np.uint8)
    cv2.imwrite(dst, img, [cv2.IMWRITE_JPEG_QUALITY, 88])

credits = []
for env, ids in CANDIDATES.items():
    dst = f"{OUT}/{env}.jpg"
    if os.path.exists(dst):
        print("cached", env); continue
    for i in ids:
        try:
            from_jpg(get(f"https://dl.polyhaven.org/file/ph-assets/HDRIs/extra/Tonemapped%20JPG/{i}.jpg"), dst)
        except Exception as e:
            try:
                from_hdr(get(f"https://dl.polyhaven.org/file/ph-assets/HDRIs/hdr/2k/{i}_2k.hdr"), dst)
            except Exception as e2:
                print("miss", env, i, e, e2); continue
        print("ok", env, i, os.path.getsize(dst)); credits.append(f"{env}: {i} (polyhaven.com, CC0)"); break
open(f"{OUT}/CREDITS.txt", "a").write("\n".join(credits) + "\n")
