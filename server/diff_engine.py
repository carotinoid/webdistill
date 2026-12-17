import difflib
import json
from typing import Any, Dict, List, Optional


def _block_key(block: List[Any]) -> str:
    return json.dumps(block, ensure_ascii=False, separators=(",", ":"))


def compute_document_diff(
    prev_doc: Dict[str, Any], new_doc: Dict[str, Any]
) -> Optional[Dict[str, Any]]:
    """
    Computes a block-level DOM Diff (ADD, DEL, REPLACE) relative to prev_doc.
    Returns None if the diff is not significantly smaller than the full document.
    """
    old_blocks = prev_doc.get("blocks", [])
    new_blocks = new_doc.get("blocks", [])
    old_keys = [_block_key(b) for b in old_blocks]
    new_keys = [_block_key(b) for b in new_blocks]

    matcher = difflib.SequenceMatcher(None, old_keys, new_keys, autojunk=False)
    if matcher.ratio() < 0.35:
        return None

    ops: List[List[Any]] = []
    for tag, i1, i2, j1, j2 in matcher.get_opcodes():
        if tag == "equal":
            continue
        elif tag == "replace":
            ops.append(["R", i1, i2, new_blocks[j1:j2]])
        elif tag == "delete":
            ops.append(["D", i1, i2])
        elif tag == "insert":
            ops.append(["A", i1, new_blocks[j1:j2]])

    return {
        "ver": 1,
        "base_page_id": prev_doc["page_id"],
        "page_id": new_doc["page_id"],
        "title": new_doc.get("title", ""),
        "base_url": new_doc.get("base_url", ""),
        "url_table": new_doc.get("url_table", []),
        "ops": ops,
    }


def apply_document_diff(
    base_doc: Dict[str, Any], diff_doc: Dict[str, Any]
) -> Dict[str, Any]:
    """Applies a DocumentDiff to base_doc to reconstruct the updated DocumentIR."""
    old_blocks = base_doc.get("blocks", [])
    result_blocks: List[List[Any]] = []
    cursor = 0

    for op in diff_doc.get("ops", []):
        kind = op[0]
        if kind == "R":
            _, i1, i2, replacement = op
            result_blocks.extend(old_blocks[cursor:i1])
            result_blocks.extend(replacement)
            cursor = i2
        elif kind == "D":
            _, i1, i2 = op
            result_blocks.extend(old_blocks[cursor:i1])
            cursor = i2
        elif kind == "A":
            _, i1, inserted = op
            result_blocks.extend(old_blocks[cursor:i1])
            result_blocks.extend(inserted)
            cursor = i1

    result_blocks.extend(old_blocks[cursor:])
    return {
        "ver": diff_doc.get("ver", 1),
        "page_id": diff_doc["page_id"],
        "title": diff_doc.get("title", base_doc.get("title", "")),
        "base_url": diff_doc.get("base_url", base_doc.get("base_url", "")),
        "url_table": diff_doc.get("url_table", base_doc.get("url_table", [])),
        "blocks": result_blocks,
    }
