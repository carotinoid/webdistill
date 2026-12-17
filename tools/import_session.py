"""
Path A — Trusted Environment Session Importer.
Launches a real headed Chromium browser on your trusted desktop/laptop so you can
complete Google OAuth / 2FA normally without bot blocks, then encrypts storageState
into the server's AuthVault.
"""
import argparse
from playwright.sync_api import sync_playwright
from server.auth_vault import AuthVault


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", required=True, help="Login URL (e.g., https://accounts.google.com)")
    parser.add_argument("--profile", default="default", help="Target profile_id in AuthVault")
    parser.add_argument("--vault-dir", default="./vault_data")
    args = parser.parse_args()

    vault = AuthVault(vault_dir=args.vault_dir)
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=False)
        ctx = browser.new_context()
        page = ctx.new_page()
        page.goto(args.url)
        input("Complete login in the browser window, then press ENTER here to export session...")
        state = ctx.storage_state()
        browser.close()

    encrypted = vault.encrypt_storage_state(state)
    out_path = vault.save_imported_session(args.profile, encrypted)
    print(f"Encrypted session saved to {out_path} ({len(encrypted)} bytes)")


if __name__ == "__main__":
    main()
