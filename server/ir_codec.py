import hashlib
import json
import os
import zlib
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlparse

try:
    import cbor2
except ImportError:
    cbor2 = None

try:
    import zstandard as zstd
except ImportError:
    zstd = None


class BlockType:
    H1 = 1
    H2 = 2
    H3 = 3
    P = 4
    LI = 5
    QUOTE = 6
    CODE = 7
    TABLE = 8
    LINK = 9
    IMG = 10
    FORM_INPUT = 11
    BUTTON = 12
    HR = 13


def _split_url_prefix(url: str) -> Tuple[str, str]:
    parsed = urlparse(url)
    if not parsed.scheme or not parsed.netloc:
        return "", url
    path = parsed.path or "/"
    idx = path.rfind("/")
    prefix_path = path[: idx + 1] if idx >= 0 else "/"
    prefix = f"{parsed.scheme}://{parsed.netloc}{prefix_path}"
    suffix = url[len(prefix) :]
    return prefix, suffix


def build_document_ir(
    page_id: int,
    title: str,
    base_url: str,
    raw_blocks: List[List[Any]],
    next_url: Optional[str] = None,
) -> Dict[str, Any]:
    """
    Builds the compact DocumentIR structure with URL prefix interning.
    Replaces repeated URL prefixes in LINK blocks with 1-2B integer indices.
    """
    url_table: List[str] = []
    prefix_to_idx: Dict[str, int] = {}

    def intern_url(full_url: str) -> Tuple[int, str]:
        prefix, suffix = _split_url_prefix(full_url)
        if not prefix:
            return -1, full_url
        idx = prefix_to_idx.get(prefix)
        if idx is None:
            idx = len(url_table)
            url_table.append(prefix)
            prefix_to_idx[prefix] = idx
        return idx, suffix

    interned_blocks: List[List[Any]] = []
    for blk in raw_blocks:
        btype = blk[0]
        if btype == BlockType.LINK and len(blk) >= 3:
            url_idx, suffix = intern_url(str(blk[1]))
            interned_blocks.append([BlockType.LINK, url_idx, suffix, str(blk[2])])
        else:
            interned_blocks.append(blk)

    doc: Dict[str, Any] = {
        "ver": 1,
        "page_id": page_id,
        "title": title,
        "base_url": base_url,
        "url_table": url_table,
        "blocks": interned_blocks,
    }
    if next_url:
        doc["next_url"] = next_url
    return doc


def serialize_cbor(obj: Any) -> bytes:
    if cbor2 is not None:
        return cbor2.dumps(obj)
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def deserialize_cbor(data: bytes) -> Any:
    if cbor2 is not None:
        return cbor2.loads(data)
    return json.loads(data.decode("utf-8"))


class DualModeCompressor:
    """
    Implements dual-mode Zstd compression:
    1. Stateless + Pre-trained Dictionary: for resumable page bodies cached in RAM.
    2. Stateful Streaming: shared sliding window per persistent tunnel for DOM Diffs/control.
    """

    def __init__(self, dict_path: Optional[str] = None, level: int = 9):
        self.level = level
        self.dict_bytes: Optional[bytes] = None
        self.dict_id: int = 0
        self._zstd_dict = None

        if dict_path and os.path.exists(dict_path):
            with open(dict_path, "rb") as f:
                self.dict_bytes = f.read()
            self.dict_id = int(hashlib.sha256(self.dict_bytes).hexdigest()[:8], 16)
            if zstd is not None:
                self._zstd_dict = zstd.ZstdCompressionDict(self.dict_bytes)

        if zstd is not None:
            self._stateless_cctx = (
                zstd.ZstdCompressor(level=level, dict_data=self._zstd_dict)
                if self._zstd_dict
                else zstd.ZstdCompressor(level=level)
            )
            self._stateless_dctx = (
                zstd.ZstdDecompressor(dict_data=self._zstd_dict)
                if self._zstd_dict
                else zstd.ZstdDecompressor()
            )
            self._stream_cctx = zstd.ZstdCompressor(level=6)
            self._stream_comp_obj = self._stream_cctx.compressobj()
            self._stream_dctx = zstd.ZstdDecompressor()
            self._stream_decomp_obj = self._stream_dctx.decompressobj()
        else:
            self._stateless_cctx = None
            self._stream_comp_obj = None

    def compress_stateless(self, data: bytes) -> bytes:
        if zstd is not None:
            return self._stateless_cctx.compress(data)
        return zlib.compress(data, level=9)

    def decompress_stateless(self, data: bytes) -> bytes:
        if zstd is not None:
            return self._stateless_dctx.decompress(data)
        return zlib.decompress(data)

    def compress_stateful(self, data: bytes) -> bytes:
        if zstd is not None:
            out = self._stream_comp_obj.compress(data)
            out += self._stream_comp_obj.flush(zstd.COMPRESSOBJ_FLUSH_BLOCK)
            return out
        return zlib.compress(data, level=6)

    def decompress_stateful(self, data: bytes) -> bytes:
        if zstd is not None:
            return self._stream_decomp_obj.decompress(data)
        return zlib.decompress(data)
