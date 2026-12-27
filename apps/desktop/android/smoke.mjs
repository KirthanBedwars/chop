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
      const file = path.startsWith("/media/") ? (path.endsWith(".png") ? "/Palette.png" : "/Orbit.mp4") : path
      const body = await readFile("dist-android" + file).catch(() => null)
      if (!body) return route.fulfill({ status: 404 })
      await route.fulfill({ body, contentType: types[extname(file)] })
    })
    await page.addInitScript(() => {
      if (window !== top) return
      addEventListener("load", () => {
        const channel = new MessageChannel()
        channel.port1.onmessage = (event) => {
          const { id, action, offset, data, clips, share } = JSON.parse(event.data)
          let result = { error: "Unavailable in browser test" }
          if (action === "write") result = { value: offset + atob(data).length }
          if (action === "agent") result = { value: JSON.stringify({ message: "Added a title", operations: [{ title: "Sunset", start: 0, duration: 2 }] }) }
          if (action === "export") {
            window.exportedClips = clips
            channel.port1.postMessage(JSON.stringify({ id, percent: 55 }))
            setTimeout(() => channel.port1.postMessage(JSON.stringify({ id, value: true })), 750)
            return
          }
          if (action === "openExport") { window.shared = share; result = { value: true } }
          channel.port1.postMessage(JSON.stringify({ id, ...result }))
        }
        dispatchEvent(new MessageEvent("message", { data: "workspace", ports: [channel.port2] }))
      })
    })
    try {
      await page.goto("https://appassets.androidplatform.net/index.html")
      await page.locator(".guide-sample").waitFor()
      await shot("welcome")
      await page.locator(".guide-sample").tap()
      await page.locator(".open-timeline").waitFor()
      await page.frameLocator("iframe.composition").locator("video").waitFor()
      await page.locator('.review-actions [aria-label="Play"]').tap()
      await page.waitForTimeout(550)
      await page.locator('.review-actions [aria-label="Pause"]').tap()
      await expect(page.frameLocator("iframe.composition").getByText("Orbit")).toBeVisible()
      await shot("review")
      await page.locator('[title="Full screen"]').tap()
      await expect(page.locator(".android-expanded")).toBeVisible()
      await page.evaluate(() => window.workspaceBack())
      await expect(page.locator(".android-expanded")).toHaveCount(0)
      await page.locator(".open-timeline").tap()
      await expect(page.locator(".track-clip")).toHaveCount(2)
      await page.locator('.track-clip[data-kind="text"]').tap()
      const title = page.locator('.clip-fields input[type="text"]').first()
      await title.fill("Eclipse")
      await title.press("Enter")
      await expect(page.locator('.track-clip[aria-label="Eclipse"]')).toBeVisible()
      await page.locator(".clip-sections").getByText("Style").tap()
      await expect(page.getByLabel("Text color")).toHaveValue("#fff1dc")
      await shot("style")
      await page.locator('.track-clip[data-kind="video"]').tap()
      await page.locator(".clip-sections").getByText("Frame").tap()
      await expect(page.getByLabel("Scale (%)")).toBeVisible()
      await page.locator(".clip-sections").getByText("Effects").tap()
      await expect(page.getByLabel("Speed (×)")).toBeVisible()
      await page.locator(".clip-sections").getByText("Timing").tap()
      await page.getByRole("button", { name: "Split", exact: true }).tap()
      await expect(page.locator(".track-clip")).toHaveCount(3)
      await page.getByLabel("Undo edit").tap()
      await expect(page.locator(".track-clip")).toHaveCount(2)
      await page.getByLabel("Redo edit").tap()
      await expect(page.locator(".track-clip")).toHaveCount(3)
      await page.getByLabel("Select multiple clips").tap()
      await page.locator('.track-clip[data-kind="text"]').tap()
      await expect(page.getByText("2 clips selected")).toBeVisible()
      await page.getByLabel("Select multiple clips").tap()
      await page.locator(".timeline-tools").evaluate((element) => { element.scrollLeft = 0 })
      await page.frameLocator("iframe.composition").getByText("Eclipse").waitFor()
      await shot("timeline")
      await page.locator(".finish-edit").tap()
      await page.getByLabel("Toggle sidebar").tap()
      await page.locator("aside").getByText("New video", { exact: false }).first().tap()
      await page.locator(".homebox .entry").click()
      await page.keyboard.type("My next edit")
      await page.waitForTimeout(750)
      await page.reload()
      await expect(page.locator(".homebox .entry")).toContainText("My next edit")
      const bins = await page.locator(".homebox .bins").boundingBox()
      const recent = await page.locator(".resume-cuts").boundingBox()
      expect(bins.y + bins.height).toBeLessThanOrEqual(recent.y)
      await shot("draft")
      await page.locator(".resume-cuts").getByText("Orbit", { exact: false }).first().tap()
      await page.locator(".open-timeline").tap()
      await expect(page.locator(".track-clip")).toHaveCount(3)
      await page.setViewportSize({ width: 800, height: 380 })
      await page.waitForFunction(() => document.querySelector("iframe.composition")?.contentDocument?.querySelector("video")?.readyState >= 2)
      await shot("landscape")
      await page.setViewportSize({ width: 360, height: 740 })
      await page.locator(".finish-edit").tap()
      await page.getByLabel("Toggle sidebar").tap()
      await page.locator("aside").getByText("New video", { exact: false }).first().tap()
      await page.locator(".homebox .entry").click()
      await page.keyboard.press("Control+a")
      await page.keyboard.press("Backspace")
      await page.locator('.homebox input[type=file]').setInputFiles("public/Orbit.mp4")
      await page.locator(".homebox .send").tap()
      await page.getByText("Saved locally.", { exact: false }).waitFor()
      await page.locator(".chat .entry").click()
      await page.keyboard.type("Add a title")
      await page.locator(".chat .send").tap()
      await page.getByText("Use API key", { exact: true }).tap()
      await page.getByText("Apply 1 edit(s)").tap()
      await page.frameLocator("iframe.composition").getByText("Sunset").waitFor()
      await page.locator(".export").tap()
      await expect(page.locator(".cut-tools")).toContainText("55%")
      await page.locator(".receipt").getByText("Play file").tap()
      await page.waitForFunction(() => window.shared === false)
      await page.locator(".receipt").getByText("Share").tap()
      await page.waitForFunction(() => window.shared === true)
      expect(await page.evaluate(() => window.exportedClips.map((clip) => clip.kind))).toEqual(["video", "text"])
      expect(errors).toEqual([])
    } catch (error) {
      await shot("error")
      console.log((await page.locator("body").innerText()).slice(0, 1200))
      throw error
    }
    await page.close()
  }
} finally { await browser.close() }
