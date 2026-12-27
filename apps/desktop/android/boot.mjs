import { workspace } from "./workspace.mjs"
import layout from "./mobile.css?inline"

const root = document.documentElement
const theme = localStorage.theme
root.dataset.appearance = ["light", "dark"].includes(theme) ? theme : "system"
root.dataset.theme = root.dataset.appearance === "system"
  ? (matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light") : theme

const requests = new Map()
const connected = new Promise((resolve) => {
  const timer = setTimeout(() => resolve(null), 30000)
  function connect(event) {
    if (event.data !== "workspace" || !event.ports[0] || (event.source && event.source !== window)) return
    removeEventListener("message", connect)
    clearTimeout(timer)
    const port = event.ports[0]
    port.onmessage = ({ data }) => {
      const { id, value, error, percent } = JSON.parse(data)
      const pending = requests.get(id)
      if (Number.isFinite(percent)) return pending?.onProgress?.(percent)
      requests.delete(id)
      if (error) pending?.reject(new Error(error))
      else pending?.resolve(value)
    }
    resolve(port)
  }
  addEventListener("message", connect)
})
async function native(action, args = {}, id = crypto.randomUUID(), onProgress) {
  const port = await connected
  if (!port) throw Error("Android connection unavailable. Reopen the app.")
  return new Promise((resolve, reject) => {
    requests.set(id, { resolve, reject, onProgress })
    port.postMessage(JSON.stringify({ ...args, id, action }))
  })
}

window.chop = workspace(native)
window.workspaceBack = () => {
  const modal = document.querySelector("dialog[open]")
  if (modal) { modal.close(); return true }
  const expanded = document.querySelector(".android-expanded")
  if (expanded) { expanded.classList.remove("android-expanded"); return true }
  const sidebar = document.querySelector('main:not(.closed) [aria-label="Toggle sidebar"]')
  const back = document.querySelector('button[aria-label="Back"]:not(:disabled)')
  const button = document.querySelector(".guide-bar button, .finish-edit") || (innerWidth < 760 && sidebar) || back
  if (button) { button.click(); return true }
  return false
}
import("../src/main.tsx").then(() => {
  const style = document.createElement("style")
  style.textContent = layout
  document.head.append(style)
}).catch((error) => {
  document.querySelector("#root").textContent = "Cannot open the editor: " + error.message
})
