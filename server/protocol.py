import struct
from enum import IntEnum, IntFlag
from dataclasses import dataclass

MAGIC = 0x5744  # 'WD'
PROTOCOL_VERSION = 1
HEADER_FORMAT = "!HBBBBIIH"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 16 bytes
MAX_CHUNK_SIZE = 960  # Total frame <= 976 bytes (< 1024B to avoid HoL blocking)


class FrameType(IntEnum):
    REQ_URL = 0x01
    REQ_ACT = 0x02
    REQ_IMG = 0x03
    REQ_RESUME = 0x04
    REQ_AUTH_INPUT = 0x05

    JOB_ACK = 0x10
    DATA = 0x11
    DIFF_DATA = 0x12
    AUTH_SNAP = 0x13
    ERROR = 0x14

    PING = 0xFE
    PONG = 0xFF


class Priority(IntEnum):
    P0_CONTROL = 0   # ACK, Error, Auth/2FA/Captcha, Action responses
    P1_PAGE = 1      # Requested page body
    P2_IMAGE = 2     # On-demand tapped image
    P3_PREFETCH = 3  # Idle background prefetch


class FrameFlags(IntFlag):
    NONE = 0
    STATELESS_DICT_ZSTD = 1 << 0
    STATEFUL_STREAM_ZSTD = 1 << 1
    LAST_CHUNK = 1 << 2


@dataclass(slots=True)
class Frame:
    frame_type: FrameType
    priority: Priority = Priority.P1_PAGE
    flags: FrameFlags = FrameFlags.NONE
    job_id: int = 0
    offset: int = 0
    payload: bytes = b""

    def encode(self) -> bytes:
        if len(self.payload) > 65535:
            raise ValueError(f"Frame payload too large: {len(self.payload)}")
        header = struct.pack(
            HEADER_FORMAT,
            MAGIC,
            PROTOCOL_VERSION,
            int(self.frame_type),
            int(self.priority),
            int(self.flags),
            self.job_id & 0xFFFFFFFF,
            self.offset & 0xFFFFFFFF,
            len(self.payload),
        )
        return header + self.payload

    @classmethod
    def decode_header(cls, header_bytes: bytes):
        if len(header_bytes) != HEADER_SIZE:
            raise ValueError("Invalid header length")
        magic, ver, ftype, prio, flags, job_id, offset, length = struct.unpack(
            HEADER_FORMAT, header_bytes
        )
        if magic != MAGIC:
            raise ValueError(f"Invalid magic: 0x{magic:04x}")
        if ver != PROTOCOL_VERSION:
            raise ValueError(f"Unsupported protocol version: {ver}")
        return FrameType(ftype), Priority(prio), FrameFlags(flags), job_id, offset, length
