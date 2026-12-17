import asyncio
import json
import logging
import os
from pathlib import Path
from typing import Dict, List, Optional

from cryptography.fernet import Fernet

logger = logging.getLogger("webdistill.vault")


class AuthVault:
    """
    Manages isolated persistent Chromium user_data_dir profiles,
    encrypted storageState import (Path A), and periodic background Keep-Alive.
    """

    def __init__(self, vault_dir: str, encryption_key: Optional[str] = None):
        self.vault_dir = Path(vault_dir)
        self.profiles_dir = self.vault_dir / "profiles"
        self.meta_path = self.vault_dir / "keepalive_config.json"
        self.profiles_dir.mkdir(parents=True, exist_ok=True)

        if encryption_key and len(encryption_key) >= 32:
            try:
                self._fernet = Fernet(encryption_key.encode())
            except Exception:
                self._fernet = Fernet(Fernet.generate_key())
        else:
            key_file = self.vault_dir / ".vault.key"
            if key_file.exists():
                key = key_file.read_bytes().strip()
            else:
                key = Fernet.generate_key()
                key_file.write_bytes(key)
                os.chmod(key_file, 0o600)
            self._fernet = Fernet(key)

    def get_profile_dir(self, profile_id: str = "default") -> str:
        safe_id = "".join(c for c in profile_id if c.isalnum() or c in ("-", "_")) or "default"
        pdir = self.profiles_dir / safe_id
        pdir.mkdir(parents=True, exist_ok=True)
        return str(pdir)

    def encrypt_storage_state(self, storage_state: dict) -> bytes:
        raw = json.dumps(storage_state).encode("utf-8")
        return self._fernet.encrypt(raw)

    def decrypt_storage_state(self, encrypted_blob: bytes) -> dict:
        raw = self._fernet.decrypt(encrypted_blob)
        return json.loads(raw.decode("utf-8"))

    def save_imported_session(self, profile_id: str, encrypted_blob: bytes) -> Path:
        state_path = Path(self.get_profile_dir(profile_id)) / "imported_state.enc"
        state_path.write_bytes(encrypted_blob)
        return state_path

    def load_imported_session(self, profile_id: str) -> Optional[dict]:
        state_path = Path(self.get_profile_dir(profile_id)) / "imported_state.enc"
        if not state_path.exists():
            return None
        return self.decrypt_storage_state(state_path.read_bytes())

    def load_keepalive_jobs(self) -> List[Dict]:
        if not self.meta_path.exists():
            return []
        return json.loads(self.meta_path.read_text(encoding="utf-8"))

    async def keepalive_loop(self, browser_pool, interval_seconds: int = 43200):
        while True:
            try:
                jobs = self.load_keepalive_jobs()
                for job in jobs:
                    profile_id = job.get("profile_id", "default")
                    url = job.get("url")
                    if url:
                        logger.info("Keep-Alive refresh: profile=%s url=%s", profile_id, url)
                        await browser_pool.keepalive_ping(profile_id, url)
            except Exception as exc:
                logger.warning("Keep-Alive error: %s", exc)
            await asyncio.sleep(interval_seconds)
