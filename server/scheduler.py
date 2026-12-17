import asyncio
import heapq
import time
from dataclasses import dataclass, field
from typing import Dict, Optional

from server.protocol import Frame, FrameFlags, FrameType, MAX_CHUNK_SIZE, Priority


@dataclass
class CachedJob:
    job_id: int
    page_id: int
    payload: bytes
    content_type: str
    dict_id: int
    flags: FrameFlags
    created_at: float = field(default_factory=time.monotonic)


class TimeoutShieldCache:
    """
    RAM cache storing distilled & compressed job payloads (TTL 30-60 min).
    Decouples origin website timeouts from ultra-slow client downloads and enables
    byte-offset RESUME across disconnects.
    """

    def __init__(self, ttl_seconds: int = 2400):
        self.ttl_seconds = ttl_seconds
        self._jobs: Dict[int, CachedJob] = {}
        self._ir_cache: Dict[int, dict] = {}
        self._job_seq = 1

    def allocate_job_id(self) -> int:
        jid = self._job_seq
        self._job_seq += 1
        return jid

    def put_job(self, job: CachedJob):
        self._evict_expired()
        self._jobs[job.job_id] = job

    def get_job(self, job_id: int) -> Optional[CachedJob]:
        self._evict_expired()
        return self._jobs.get(job_id)

    def put_ir(self, page_id: int, doc_ir: dict):
        self._ir_cache[page_id] = doc_ir
        if len(self._ir_cache) > 128:
            oldest = min(self._ir_cache.keys())
            self._ir_cache.pop(oldest, None)

    def get_ir(self, page_id: int) -> Optional[dict]:
        return self._ir_cache.get(page_id)

    def _evict_expired(self):
        now = time.monotonic()
        expired = [jid for jid, j in self._jobs.items() if now - j.created_at > self.ttl_seconds]
        for jid in expired:
            self._jobs.pop(jid, None)


class PriorityFrameScheduler:
    """
    4-level strict priority frame multiplexer (P0 > P1 > P2 > P3).
    """

    def __init__(self):
        self._heap = []
        self._seq = 0
        self._event = asyncio.Event()

    def enqueue_frame(self, frame: Frame):
        heapq.heappush(self._heap, (int(frame.priority), self._seq, frame))
        self._seq += 1
        self._event.set()

    def enqueue_payload_chunks(
        self,
        job_id: int,
        payload: bytes,
        priority: Priority,
        flags: FrameFlags,
        start_offset: int = 0,
        frame_type: FrameType = FrameType.DATA,
    ):
        total = len(payload)
        offset = min(start_offset, total)
        if total == 0:
            self.enqueue_frame(
                Frame(frame_type, priority, flags | FrameFlags.LAST_CHUNK, job_id, 0, b"")
            )
            return

        while offset < total:
            end = min(offset + MAX_CHUNK_SIZE, total)
            chunk = payload[offset:end]
            chunk_flags = flags | (FrameFlags.LAST_CHUNK if end >= total else FrameFlags.NONE)
            self.enqueue_frame(Frame(frame_type, priority, chunk_flags, job_id, offset, chunk))
            offset = end

    async def next_frame(self) -> Frame:
        while not self._heap:
            self._event.clear()
            await self._event.wait()
        _, _, frame = heapq.heappop(self._heap)
        return frame
