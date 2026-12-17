import io
from typing import Tuple
from PIL import Image

try:
    import pillow_avif  # noqa: F401
    AVIF_AVAILABLE = True
except ImportError:
    AVIF_AVAILABLE = False


def transcode_ultra_low_bandwidth(
    raw_bytes: bytes,
    max_dim: int = 320,
    quality: int = 32,
) -> Tuple[bytes, str]:
    """
    Resizes an image to max_dim (<=320px long edge) and encodes to low-quality
    AVIF (preferred) or WebP fallback, targeting 2-5 KB per image.
    """
    with Image.open(io.BytesIO(raw_bytes)) as img:
        if img.mode not in ("RGB", "L"):
            img = img.convert("RGB")
        img.thumbnail((max_dim, max_dim), Image.Resampling.LANCZOS)

        buf = io.BytesIO()
        if AVIF_AVAILABLE:
            img.save(buf, format="AVIF", quality=quality, speed=6)
            return buf.getvalue(), "image/avif"
        else:
            img.save(buf, format="WEBP", quality=quality, method=6)
            return buf.getvalue(), "image/webp"
