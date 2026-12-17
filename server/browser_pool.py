import asyncio
import logging
from typing import Any, Dict, Optional, Tuple
from playwright.async_api import async_playwright, BrowserContext, Page, Route

from server.auth_vault import AuthVault
from server.distiller import DISTILLER_JS
from server.image_optimizer import transcode_ultra_low_bandwidth

logger = logging.getLogger("webdistill.browser")

BLOCKED_RESOURCE_TYPES = {"font", "media", "stylesheet"}
BLOCKED_DOMAIN_KEYWORDS = (
    "doubleclick.net",
    "googlesyndication.com",
    "google-analytics.com",
    "googletagmanager.com",
    "facebook.net/en_US/fbevents",
    "hotjar.com",
    "adservice.",
    "taboola.com",
    "outbrain.com",
)


class BrowserPool:
    """
    Maintains warm, persistent Chromium contexts in RAM per profile_id.
    Eliminates Cold Start and handles JS/SPA/OAuth natively.
    """

    def __init__(self, vault: AuthVault):
        self.vault = vault
        self._pw = None
        self._contexts: Dict[str, BrowserContext] = {}
        self._pages: Dict[int, Page] = {}
        self._page_seq = 1
        self._lock = asyncio.Lock()

    async def start(self):
        self._pw = await async_playwright().start()
        logger.info("Playwright browser pool started.")

    async def stop(self):
        for ctx in self._contexts.values():
            await ctx.close()
        self._contexts.clear()
        if self._pw:
            await self._pw.stop()

    async def _route_filter(self, route: Route):
        req = route.request
        url_lower = req.url.lower()
        if req.resource_type in BLOCKED_RESOURCE_TYPES:
            await route.abort()
            return
        if any(kw in url_lower for kw in BLOCKED_DOMAIN_KEYWORDS):
            await route.abort()
            return
        await route.continue_()

    async def get_context(self, profile_id: str = "default") -> BrowserContext:
        async with self._lock:
            if profile_id in self._contexts:
                return self._contexts[profile_id]

            user_data_dir = self.vault.get_profile_dir(profile_id)
            ctx = await self._pw.chromium.launch_persistent_context(
                user_data_dir=user_data_dir,
                headless=True,
                viewport={"width": 1024, "height": 1280},
                args=[
                    "--disable-blink-features=AutomationControlled",
                    "--no-sandbox",
                    "--disable-dev-shm-usage",
                ],
            )
            await ctx.route("**/*", self._route_filter)

            imported = self.vault.load_imported_session(profile_id)
            if imported and "cookies" in imported:
                try:
                    await ctx.add_cookies(imported["cookies"])
                except Exception as exc:
                    logger.warning("Failed to inject imported cookies: %s", exc)

            self._contexts[profile_id] = ctx
            return ctx

    async def navigate_and_distill(
        self, url: str, profile_id: str = "default"
    ) -> Tuple[int, Dict[str, Any]]:
        ctx = await self.get_context(profile_id)
        page = await ctx.new_page()
        await page.goto(url, wait_until="domcontentloaded", timeout=25000)
        try:
            await page.wait_for_load_state("networkidle", timeout=4000)
        except Exception:
            pass

        distilled = await page.evaluate(DISTILLER_JS)
        page_id = self._page_seq
        self._page_seq += 1
        self._pages[page_id] = page

        if len(self._pages) > 32:
            oldest_id = min(self._pages.keys())
            old_page = self._pages.pop(oldest_id)
            await old_page.close()

        return page_id, distilled

    async def perform_action(
        self, page_id: int, act_id: int, payload: str = ""
    ) -> Tuple[int, Dict[str, Any]]:
        page = self._pages.get(page_id)
        if page is None:
            raise ValueError(f"Page {page_id} expired or not found")

        locator = page.locator(f"[data-wd-act-id='{act_id}']").first
        tag_name = await locator.evaluate("el => el.tagName")
        if tag_name in ("INPUT", "TEXTAREA"):
            await locator.fill(payload)
            if payload.endswith("\n"):
                await locator.press("Enter")
        elif tag_name == "SELECT":
            await locator.select_option(payload)
        else:
            await locator.click(timeout=10000)

        try:
            await page.wait_for_load_state("networkidle", timeout=3500)
        except Exception:
            await asyncio.sleep(0.5)

        distilled = await page.evaluate(DISTILLER_JS)
        new_page_id = self._page_seq
        self._page_seq += 1
        self._pages[new_page_id] = page
        return new_page_id, distilled

    async def fetch_image(
        self, page_id: int, img_id: int, max_dim: int = 320
    ) -> Tuple[bytes, str]:
        page = self._pages.get(page_id)
        if page is None:
            raise ValueError(f"Page {page_id} expired or not found")
        locator = page.locator(f"[data-wd-img-id='{img_id}']").first
        raw_png = await locator.screenshot(type="png", timeout=10000)
        return transcode_ultra_low_bandwidth(raw_png, max_dim=max_dim, quality=32)

    async def capture_auth_snapshot(self, page_id: int) -> Tuple[bytes, str]:
        """Path B: Low-bandwidth cropped snapshot for 2FA / CAPTCHA / login recovery."""
        page = self._pages.get(page_id)
        if page is None:
            raise ValueError(f"Page {page_id} not found")
        form = page.locator("form").first
        if await form.count() > 0:
            raw_png = await form.screenshot(type="png", timeout=8000)
        else:
            raw_png = await page.screenshot(type="png", full_page=False)
        return transcode_ultra_low_bandwidth(raw_png, max_dim=320, quality=35)

    async def send_auth_input(
        self, page_id: int, x: Optional[int] = None, y: Optional[int] = None, text: Optional[str] = None
    ) -> Tuple[int, Dict[str, Any]]:
        page = self._pages.get(page_id)
        if page is None:
            raise ValueError(f"Page {page_id} not found")
        if x is not None and y is not None:
            await page.mouse.click(x, y)
        if text:
            await page.keyboard.type(text)
            await page.keyboard.press("Enter")
        await asyncio.sleep(1.5)
        distilled = await page.evaluate(DISTILLER_JS)
        new_page_id = self._page_seq
        self._page_seq += 1
        self._pages[new_page_id] = page
        return new_page_id, distilled

    async def keepalive_ping(self, profile_id: str, url: str):
        ctx = await self.get_context(profile_id)
        page = await ctx.new_page()
        try:
            await page.goto(url, wait_until="domcontentloaded", timeout=20000)
            await asyncio.sleep(1.0)
        finally:
            await page.close()
