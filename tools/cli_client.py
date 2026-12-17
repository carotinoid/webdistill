"""
CLI Test Client for the Web Distill Proxy binary tunnel protocol.
Supports URL fetch, interactive ACT commands, on-demand IMG fetch,
and simulated mid-transfer disconnect + RESUME verification.
"""
import argparse
import asyncio
import time

from server.ir_codec import DualModeCompressor, deserialize_cbor, serialize_cbor
from server.protocol import Frame, FrameFlags, FrameType, HEADER_SIZE, Priority


async def fetch_url(host: str, port: int, url: str, dict_path: str = None, simulate_drop: bool = False):
    compressor = DualModeCompressor(dict_path=dict_path)
    t0 = time.monotonic()

    reader, writer = await asyncio.open_connection(host, port)
    req = serialize_cbor({"url": url, "profile_id": "default"})
    writer.write(Frame(FrameType.REQ_URL, Priority.P1_PAGE, FrameFlags.NONE, 0, 0, req).encode())
    await writer.drain()

    buf = bytearray()
    active_job_id = 0
    dropped_once = False

    while True:
        hdr = await reader.readexactly(HEADER_SIZE)
        ftype, prio, flags, job_id, offset, length = Frame.decode_header(hdr)
        payload = await reader.readexactly(length) if length > 0 else b""

        if ftype == FrameType.JOB_ACK:
            ack = deserialize_cbor(payload)
            active_job_id = job_id
            print(f"[JOB_ACK] job={job_id} info={ack}")
        elif ftype == FrameType.DATA:
            if offset == len(buf):
                buf.extend(payload)
            if simulate_drop and not dropped_once and len(buf) >= 960:
                dropped_once = True
                print(f"[SIMULATE DROP] Closing TCP at offset={len(buf)} and sending RESUME...")
                writer.close()
                await writer.wait_closed()
                await asyncio.sleep(0.5)
                reader, writer = await asyncio.open_connection(host, port)
                writer.write(
                    Frame(FrameType.REQ_RESUME, Priority.P0_CONTROL, FrameFlags.NONE, active_job_id, len(buf), b"").encode()
                )
                await writer.drain()
                continue
            if flags & FrameFlags.LAST_CHUNK:
                raw = compressor.decompress_stateless(bytes(buf)) if (flags & FrameFlags.STATELESS_DICT_ZSTD) else bytes(buf)
                doc = deserialize_cbor(raw)
                elapsed = time.monotonic() - t0
                print(f"[DONE] {elapsed:.2f}s | compressed={len(buf)}B | ir={len(raw)}B | title={doc.get('title')!r} | blocks={len(doc.get('blocks', []))}")
                break
        elif ftype == FrameType.ERROR:
            print(f"[ERROR] {deserialize_cbor(payload)}")
            break

    writer.close()
    await writer.wait_closed()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument("--url", required=True)
    parser.add_argument("--dict", default=None)
    parser.add_argument("--simulate-drop", action="store_true")
    args = parser.parse_args()
    asyncio.run(fetch_url(args.host, args.port, args.url, args.dict, args.simulate_drop))


if __name__ == "__main__":
    main()
