import asyncio
import io
import unittest
from PIL import Image

from server.diff_engine import apply_document_diff, compute_document_diff
from server.image_optimizer import transcode_ultra_low_bandwidth
from server.ir_codec import (
    BlockType,
    DualModeCompressor,
    build_document_ir,
    deserialize_cbor,
    serialize_cbor,
)
from server.protocol import Frame, FrameFlags, FrameType, HEADER_SIZE, Priority
from server.scheduler import CachedJob, PriorityFrameScheduler, TimeoutShieldCache


class TestWebDistillCore(unittest.TestCase):
    def test_frame_encode_decode(self):
        orig = Frame(
            frame_type=FrameType.DATA,
            priority=Priority.P1_PAGE,
            flags=FrameFlags.STATELESS_DICT_ZSTD | FrameFlags.LAST_CHUNK,
            job_id=42,
            offset=960,
            payload=b"hello-world",
        )
        wire = orig.encode()
        ftype, prio, flags, jid, off, length = Frame.decode_header(wire[:HEADER_SIZE])
        self.assertEqual(ftype, FrameType.DATA)
        self.assertEqual(prio, Priority.P1_PAGE)
        self.assertEqual(flags, FrameFlags.STATELESS_DICT_ZSTD | FrameFlags.LAST_CHUNK)
        self.assertEqual(jid, 42)
        self.assertEqual(off, 960)
        self.assertEqual(length, len(b"hello-world"))
        self.assertEqual(wire[HEADER_SIZE:], b"hello-world")

    def test_ir_url_interning_and_compression(self):
        raw_blocks = [
            [BlockType.H1, "초저속 웹 증류 테스트"],
            [BlockType.P, "본문 문단 텍스트입니다. " * 20],
            [BlockType.LINK, "https://example.com/news/2026/article-1", "기사 1"],
            [BlockType.LINK, "https://example.com/news/2026/article-2", "기사 2"],
            [BlockType.LINK, "https://example.com/news/2026/article-3", "기사 3"],
            [BlockType.IMG, 1, 640, 480, "테스트 이미지"],
            [BlockType.FORM_INPUT, 1, "text", "검색어", ""],
            [BlockType.BUTTON, 2, "검색"],
        ]
        doc = build_document_ir(1, "테스트", "https://example.com/news/2026/", raw_blocks)
        self.assertEqual(len(doc["url_table"]), 1)
        self.assertEqual(doc["url_table"][0], "https://example.com/news/2026/")

        cbor_bytes = serialize_cbor(doc)
        comp = DualModeCompressor()
        compressed = comp.compress_stateless(cbor_bytes)
        restored = deserialize_cbor(comp.decompress_stateless(compressed))
        self.assertEqual(restored["title"], "테스트")
        self.assertEqual(len(restored["blocks"]), len(raw_blocks))
        self.assertLess(len(compressed), len(cbor_bytes))

    def test_dom_diff_and_patch(self):
        doc1 = build_document_ir(
            1, "Board", "https://example.com/",
            [[BlockType.H1, "Board"]] + [[BlockType.P, f"Item {i}"] for i in range(20)]
        )
        doc2 = build_document_ir(
            2, "Board", "https://example.com/",
            [[BlockType.H1, "Board"]] + [[BlockType.P, f"Item {i}"] for i in range(19)] + [[BlockType.P, "Item 19 UPDATED"]]
        )
        diff = compute_document_diff(doc1, doc2)
        self.assertIsNotNone(diff)
        reconstructed = apply_document_diff(doc1, diff)
        self.assertEqual(reconstructed["blocks"], doc2["blocks"])
        self.assertEqual(reconstructed["page_id"], 2)

    def test_priority_scheduler_and_resume(self):
        async def _run():
            sched = PriorityFrameScheduler()
            cache = TimeoutShieldCache(ttl_seconds=600)
            payload = b"X" * 2500
            jid = cache.allocate_job_id()
            cache.put_job(CachedJob(jid, 1, payload, "application/vnd.wd.ir+cbor", 0, FrameFlags.STATELESS_DICT_ZSTD))

            # Enqueue P3 prefetch first, then P0 control frame -> P0 must pop first!
            sched.enqueue_payload_chunks(jid, payload, Priority.P3_PREFETCH, FrameFlags.STATELESS_DICT_ZSTD)
            sched.enqueue_frame(Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, jid, 0, b"ack"))

            first = await sched.next_frame()
            self.assertEqual(first.priority, Priority.P0_CONTROL)
            self.assertEqual(first.frame_type, FrameType.JOB_ACK)

            # Test RESUME from offset 960
            sched2 = PriorityFrameScheduler()
            sched2.enqueue_payload_chunks(jid, payload, Priority.P1_PAGE, FrameFlags.STATELESS_DICT_ZSTD, start_offset=960)
            resumed = bytearray()
            while True:
                fr = await sched2.next_frame()
                resumed.extend(fr.payload)
                if fr.flags & FrameFlags.LAST_CHUNK:
                    break
            self.assertEqual(bytes(resumed), payload[960:])

        asyncio.run(_run())

    def test_ultra_low_bandwidth_image_transcode(self):
        img = Image.new("RGB", (1200, 800), color=(40, 110, 180))
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        out_bytes, mime = transcode_ultra_low_bandwidth(buf.getvalue(), max_dim=320, quality=32)
        self.assertIn(mime, ("image/avif", "image/webp"))
        self.assertLess(len(out_bytes), 5000)


if __name__ == "__main__":
    unittest.main()
