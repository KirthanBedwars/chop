import { chromium, expect } from "@playwright/test"
import { mkdir, readFile } from "node:fs/promises"
import { extname } from "node:path"

await mkdir("screens", { recursive: true })
const browser = await chromium.launch({ channel: "chrome", headless: true })
const types = { ".js": "text/javascript", ".html": "text/html", ".css": "text/css", ".mp4": "video/mp4", ".woff2": "font/woff2" }
try {
  for (const colorScheme of ["light", "dark"]) {
    const page = await browser.newPage({ viewport: { width: 360, height: 740 }, hasTouch: true, isMobile: true, colorScheme, reducedMotion: "reduce" })
    page.setDefaultTimeout(10000)
    const errors = []
    const shot = (name) => page.screenshot({ path: `screens/${colorScheme}-${name}.png` })
    page.on("pageerror", (error) => { console.error(error); errors.push(error.message) })
    page.on("console", (message) => { if (message.type() === "error") console.error(message.text()) })
    await page.route("**/*", async (route) => {
      const path = new URL(route.request().url()).pathname
      const file = path.startsWith("/media/") ? "/Orbit.mp4" : path
      const body = await readFile("dist-android" + file).catch(() => null)
      if (!body) return route.fulfill({ status: 404 })
      await route.fulfill({ body, contentType: types[extname(file)] })
    })
    await page.addInitScript(() => {
      if (window !== top) return
      addEventListener("load", () => {
        const channel = new MessageChannel()
        channel.port1.onmessage = (event) => {
          const { id, action, offset, data } = JSON.parse(event.data)
          const result = action === "write" ? { value: offset + atob(data).length } : { error: "Unavailable in browser test" }
          channel.port1.postMessage(JSON.stringify({ id, ...result }))
        }
        dispatchEvent(new MessageEvent("message", { data: "workspace", ports: [channel.port2] }))
      })
    })
    try {
      await page.goto("https://appassets.androidplatform.net/index.html")
      await page.getByText("Open sample project").waitFor()
      await shot("welcome")
      await page.getByText("Open sample project").tap()
      await page.locator(".open-timeline").waitFor()
      await page.frameLocator("iframe.composition").locator("video").waitFor()
      await page.locator('.review-actions [aria-label="Play"]').tap()
      await page.waitForTimeout(550)
      await page.locator('.review-actions [aria-label="Pause"]').tap()
      await shot("review")
      await page.locator(".open-timeline").tap()
      await page.locator(".track-clip").tap()
      await page.getByRole("button", { name: "Split", exact: true }).tap()
      await expect(page.locator(".track-clip")).toHaveCount(2)
      await page.getByLabel("Undo edit").tap()
      await expect(page.locator(".track-clip")).toHaveCount(1)
      await page.getByLabel("Redo edit").tap()
      await expect(page.locator(".track-clip")).toHaveCount(2)
      await shot("timeline")
      await page.locator(".finish-edit").tap()
      await page.getByLabel("Toggle sidebar").tap()
      await page.locator("aside").getByText("New video", { exact: false }).first().tap()
      await page.locator(".homebox .entry").click()
      await page.keyboard.type("My next edit")
      await page.waitForTimeout(750)
      await page.reload()
      await expect(page.locator(".homebox .entry")).toContainText("My next edit")
      await shot("draft")
      await page.getByLabel("Toggle sidebar").tap()
      await page.locator("aside .nav-video").filter({ hasText: "Orbit" }).first().tap()
      await page.locator(".open-timeline").tap()
      await expect(page.locator(".track-clip")).toHaveCount(2)
      await page.setViewportSize({ width: 800, height: 380 })
      await shot("landscape")
      expect(errors).toEqual([])
    } catch (error) {
      await shot("error")
      console.log((await page.locator("body").innerText()).slice(0, 1200))
      throw error
    }
    await page.close()
  }
} finally { await browser.close() }
