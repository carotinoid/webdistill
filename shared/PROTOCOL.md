# Web Distill Proxy Binary Protocol (v1)

## 1. Frame Header (16 bytes, Big-Endian)

| Offset | Size | Field | Description |
|--------|------|-------|-------------|
| 0 | 2B | `magic` | `0x5744` (`"WD"`) |
| 2 | 1B | `version` | `0x01` |
| 3 | 1B | `frame_type` | Message type (see table below) |
| 4 | 1B | `priority` | `0`=P0 (Control/Action/Auth), `1`=P1 (Page), `2`=P2 (Image), `3`=P3 (Prefetch) |
| 5 | 1B | `flags` | Bit0: Stateless Dict-Zstd, Bit1: Stateful Stream-Zstd, Bit2: Last Chunk |
| 6 | 4B | `job_id` | Unsigned 32-bit Job identifier |
| 10 | 4B | `offset` | Byte offset within job payload (used for `DATA` and `REQ_RESUME`) |
| 14 | 2B | `length` | Payload length in bytes (max 960B so total frame <= 976B) |

## 2. Frame Types

| Code | Name | Direction | Payload (CBOR or Raw) |
|------|------|-----------|-----------------------|
| `0x01` | `REQ_URL` | C -> S | CBOR `{url, profile_id?, prefetch?}` |
| `0x02` | `REQ_ACT` | C -> S | CBOR `{page_id, act_id, payload}` |
| `0x03` | `REQ_IMG` | C -> S | CBOR `{page_id, img_id, max_dim?}` |
| `0x04` | `REQ_RESUME` | C -> S | Empty (uses header `job_id` & `offset`) |
| `0x05` | `REQ_AUTH_INPUT` | C -> S | CBOR `{page_id, snapshot_only?, x?, y?, text?}` |
| `0x10` | `JOB_ACK` | S -> C | CBOR `{job_id, page_id, total_size, content_type, dict_id}` |
| `0x11` | `DATA` | S -> C | Raw chunk bytes (<= 960B) at `offset` |
| `0x12` | `DIFF_DATA` | S -> C | Stateful Zstd compressed CBOR `DocumentDiff` |
| `0x13` | `AUTH_SNAP` | S -> C | CBOR `{page_id, mime, image}` |
| `0x14` | `ERROR` | S -> C | CBOR `{code, message}` |
| `0xFE` | `PING` | Both | Optional 8-byte timestamp |
| `0xFF` | `PONG` | Both | Echo timestamp |
