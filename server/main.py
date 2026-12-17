import argparse
import asyncio
import logging
import os
import ssl
from typing import Optional

from server.auth_vault import AuthVault
from server.browser_pool import BrowserPool
from server.diff_engine import compute_document_diff
from server.ir_codec import (
    DualModeCompressor,
    build_document_ir,
    deserialize_cbor,
    serialize_cbor,
)
from server.protocol import (
    Frame,
    FrameFlags,
    FrameType,
    HEADER_SIZE,
    Priority,
)
from server.scheduler import CachedJob, PriorityFrameScheduler, TimeoutShieldCache

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("webdistill.server")


class TunnelSession:
    def __init__(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        browser_pool: BrowserPool,
        cache: TimeoutShieldCache,
        dict_path: Optional[str],
    ):
        self.reader = reader
        self.writer = writer
        self.browser_pool = browser_pool
        self.cache = cache
        self.compressor = DualModeCompressor(dict_path=dict_path)
        self.scheduler = PriorityFrameScheduler()
        self._closed = False

    async def run(self):
        writer_task = asyncio.create_task(self._writer_loop())
        try:
            while True:
                header_bytes = await self.reader.readexactly(HEADER_SIZE)
                ftype, prio, flags, job_id, offset, length = Frame.decode_header(header_bytes)
                payload = await self.reader.readexactly(length) if length > 0 else b""
                asyncio.create_task(self._handle_frame(ftype, prio, flags, job_id, offset, payload))
        except (asyncio.IncompleteReadError, ConnectionResetError):
            logger.info("Client disconnected.")
        except Exception as exc:
            logger.exception("Tunnel error: %s", exc)
        finally:
            self._closed = True
            writer_task.cancel()
            self.writer.close()
            await self.writer.wait_closed()

    async def _writer_loop(self):
        while not self._closed:
            frame = await self.scheduler.next_frame()
            self.writer.write(frame.encode())
            await self.writer.drain()

    def _send_error(self, job_id: int, code: int, message: str):
        body = serialize_cbor({"code": code, "message": message})
        self.scheduler.enqueue_frame(
            Frame(FrameType.ERROR, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, body)
        )

    async def _handle_frame(
        self,
        ftype: FrameType,
        prio: Priority,
        flags: FrameFlags,
        job_id: int,
        offset: int,
        payload: bytes,
    ):
        try:
            if ftype == FrameType.PING:
                self.scheduler.enqueue_frame(
                    Frame(FrameType.PONG, Priority.P0_CONTROL, FrameFlags.NONE, 0, 0, payload)
                )
                return

            if ftype == FrameType.REQ_RESUME:
                cached = self.cache.get_job(job_id)
                if not cached:
                    self._send_error(job_id, 404, "Job expired or not found in RAM cache")
                    return
                logger.info("Resuming job=%d from offset=%d/%d", job_id, offset, len(cached.payload))
                self.scheduler.enqueue_payload_chunks(
                    job_id=job_id,
                    payload=cached.payload,
                    priority=Priority.P1_PAGE,
                    flags=cached.flags,
                    start_offset=offset,
                )
                return

            req = deserialize_cbor(payload) if payload else {}

            if ftype == FrameType.REQ_URL:
                await self._handle_url_request(req)
            elif ftype == FrameType.REQ_ACT:
                await self._handle_act_request(req)
            elif ftype == FrameType.REQ_IMG:
                await self._handle_img_request(req)
            elif ftype == FrameType.REQ_AUTH_INPUT:
                await self._handle_auth_input(req)
        except Exception as exc:
            logger.exception("Request handling failed: %s", exc)
            self._send_error(job_id, 500, str(exc))

    async def _handle_url_request(self, req: dict):
        url = req["url"]
        profile_id = req.get("profile_id", "default")
        is_prefetch = bool(req.get("prefetch", False))
        job_id = self.cache.allocate_job_id()

        ack_prelim = serialize_cbor({"job_id": job_id, "status": "processing"})
        self.scheduler.enqueue_frame(
            Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, ack_prelim)
        )

        page_id, distilled = await self.browser_pool.navigate_and_distill(url, profile_id)
        doc_ir = build_document_ir(
            page_id=page_id,
            title=distilled["title"],
            base_url=distilled["base_url"],
            raw_blocks=distilled["blocks"],
            next_url=distilled.get("next_url"),
        )
        self.cache.put_ir(page_id, doc_ir)

        ir_cbor = serialize_cbor(doc_ir)
        compressed = self.compressor.compress_stateless(ir_cbor)
        cached = CachedJob(
            job_id=job_id,
            page_id=page_id,
            payload=compressed,
            content_type="application/vnd.wd.ir+cbor",
            dict_id=self.compressor.dict_id,
            flags=FrameFlags.STATELESS_DICT_ZSTD,
        )
        self.cache.put_job(cached)

        ack_ready = serialize_cbor({
            "job_id": job_id,
            "page_id": page_id,
            "total_size": len(compressed),
            "content_type": cached.content_type,
            "dict_id": cached.dict_id,
        })
        self.scheduler.enqueue_frame(
            Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, ack_ready)
        )
        self.scheduler.enqueue_payload_chunks(
            job_id=job_id,
            payload=compressed,
            priority=Priority.P3_PREFETCH if is_prefetch else Priority.P1_PAGE,
            flags=cached.flags,
        )

    async def _handle_act_request(self, req: dict):
        prev_page_id = int(req["page_id"])
        act_id = int(req["act_id"])
        act_payload = str(req.get("payload", ""))
        job_id = self.cache.allocate_job_id()

        new_page_id, distilled = await self.browser_pool.perform_action(
            prev_page_id, act_id, act_payload
        )
        new_ir = build_document_ir(
            page_id=new_page_id,
            title=distilled["title"],
            base_url=distilled["base_url"],
            raw_blocks=distilled["blocks"],
            next_url=distilled.get("next_url"),
        )
        self.cache.put_ir(new_page_id, new_ir)

        prev_ir = self.cache.get_ir(prev_page_id)
        diff_obj = compute_document_diff(prev_ir, new_ir) if prev_ir else None

        if diff_obj is not None:
            raw_diff = serialize_cbor(diff_obj)
            compressed = self.compressor.compress_stateful(raw_diff)
            ack = serialize_cbor({
                "job_id": job_id,
                "page_id": new_page_id,
                "total_size": len(compressed),
                "content_type": "application/vnd.wd.diff+cbor",
                "dict_id": 0,
            })
            self.scheduler.enqueue_frame(
                Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, ack)
            )
            self.scheduler.enqueue_payload_chunks(
                job_id=job_id,
                payload=compressed,
                priority=Priority.P0_CONTROL,
                flags=FrameFlags.STATEFUL_STREAM_ZSTD,
                frame_type=FrameType.DIFF_DATA,
            )
        else:
            compressed = self.compressor.compress_stateless(serialize_cbor(new_ir))
            cached = CachedJob(
                job_id=job_id,
                page_id=new_page_id,
                payload=compressed,
                content_type="application/vnd.wd.ir+cbor",
                dict_id=self.compressor.dict_id,
                flags=FrameFlags.STATELESS_DICT_ZSTD,
            )
            self.cache.put_job(cached)
            ack = serialize_cbor({
                "job_id": job_id,
                "page_id": new_page_id,
                "total_size": len(compressed),
                "content_type": cached.content_type,
                "dict_id": cached.dict_id,
            })
            self.scheduler.enqueue_frame(
                Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, ack)
            )
            self.scheduler.enqueue_payload_chunks(
                job_id=job_id,
                payload=compressed,
                priority=Priority.P0_CONTROL,
                flags=cached.flags,
            )

    async def _handle_img_request(self, req: dict):
        page_id = int(req["page_id"])
        img_id = int(req["img_id"])
        max_dim = int(req.get("max_dim", 320))
        job_id = self.cache.allocate_job_id()

        img_bytes, mime = await self.browser_pool.fetch_image(page_id, img_id, max_dim=max_dim)
        cached = CachedJob(
            job_id=job_id,
            page_id=page_id,
            payload=img_bytes,
            content_type=mime,
            dict_id=0,
            flags=FrameFlags.NONE,
        )
        self.cache.put_job(cached)
        ack = serialize_cbor({
            "job_id": job_id,
            "page_id": page_id,
            "img_id": img_id,
            "total_size": len(img_bytes),
            "content_type": mime,
            "dict_id": 0,
        })
        self.scheduler.enqueue_frame(
            Frame(FrameType.JOB_ACK, Priority.P0_CONTROL, FrameFlags.NONE, job_id, 0, ack)
        )
        self.scheduler.enqueue_payload_chunks(
            job_id=job_id,
            payload=img_bytes,
            priority=Priority.P2_IMAGE,
            flags=FrameFlags.NONE,
        )

    async def _handle_auth_input(self, req: dict):
        page_id = int(req["page_id"])
        job_id = self.cache.allocate_job_id()
        if req.get("snapshot_only"):
            img_bytes, mime = await self.browser_pool.capture_auth_snapshot(page_id)
            snap = serialize_cbor({"page_id": page_id, "mime": mime, "image": img_bytes})
            self.scheduler.enqueue_payload_chunks(
                job_id=job_id,
                payload=snap,
                priority=Priority.P0_CONTROL,
                flags=FrameFlags.NONE,
                frame_type=FrameType.AUTH_SNAP,
            )
            return

        new_page_id, distilled = await self.browser_pool.send_auth_input(
            page_id, x=req.get("x"), y=req.get("y"), text=req.get("text")
        )
        doc_ir = build_document_ir(
            page_id=new_page_id,
            title=distilled["title"],
            base_url=distilled["base_url"],
            raw_blocks=distilled["blocks"],
        )
        compressed = self.compressor.compress_stateless(serialize_cbor(doc_ir))
        self.scheduler.enqueue_payload_chunks(
            job_id=job_id,
            payload=compressed,
            priority=Priority.P0_CONTROL,
            flags=FrameFlags.STATELESS_DICT_ZSTD,
        )


async def run_server(host: str, port: int, cert: Optional[str], key: Optional[str]):
    vault_dir = os.environ.get("WD_VAULT_DIR", "./vault_data")
    vault_key = os.environ.get("WD_VAULT_KEY")
    dict_path = os.environ.get("WD_DICT_PATH", "./shared/zstd_dict.bin")
    if not os.path.exists(dict_path):
        dict_path = None

    vault = AuthVault(vault_dir=vault_dir, encryption_key=vault_key)
    browser_pool = BrowserPool(vault=vault)
    await browser_pool.start()

    cache = TimeoutShieldCache(ttl_seconds=2400)
    keepalive_task = asyncio.create_task(vault.keepalive_loop(browser_pool))

    ssl_ctx = None
    if cert and key and os.path.exists(cert) and os.path.exists(key):
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ssl_ctx.load_cert_chain(certfile=cert, keyfile=key)
        logger.info("TLS 1.3 enabled with %s", cert)
    else:
        logger.warning("Running without TLS cert/key (dev mode). Provide --cert and --key for TLS 1.3.")

    async def client_connected(reader: asyncio.StreamReader, writer: asyncio.StreamWriter):
        peer = writer.get_extra_info("peername")
        logger.info("Tunnel connected from %s", peer)
        session = TunnelSession(reader, writer, browser_pool, cache, dict_path)
        await session.run()

    server = await asyncio.start_server(client_connected, host, port, ssl=ssl_ctx)
    logger.info("Web Distill Proxy listening on %s:%d", host, port)
    try:
        async with server:
            await server.serve_forever()
    finally:
        keepalive_task.cancel()
        await browser_pool.stop()


def main():
    parser = argparse.ArgumentParser(description="Ultra-Low Bandwidth Web Distill Proxy Server")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument("--cert", default=None, help="TLS 1.3 certificate PEM")
    parser.add_argument("--key", default=None, help="TLS 1.3 private key PEM")
    args = parser.parse_args()
    asyncio.run(run_server(args.host, args.port, args.cert, args.key))


if __name__ == "__main__":
    main()
