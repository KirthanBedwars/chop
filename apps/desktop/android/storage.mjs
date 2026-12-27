import { get, set } from "idb-keyval"
import { assemble, check, duration, edit, layer } from "./timeline.mjs"

export const uuid = () => crypto.randomUUID()
export const media = (name) => `/media/${encodeURIComponent(name)}`
export const threads = (video) => [video, ...(video.threads || [])]
export const sources = (video) => threads(video).flatMap((thread) => thread.messages.flatMap((message) => message.assets))
const key = "android.workspace.v1"
const extension = { "video/quicktime": "mov", "audio/mp4": "m4a", "audio/mpeg": "mp3", "image/jpeg": "jpg" }
const formats = new Set("mp4 webm mov m4a mp3 wav ogg jpg png webp gif aac".split(" "))

async function metadata(file) {
  const kind = file.type.split("/")[0]
  if (!["audio", "video", "image"].includes(kind)) return {}
  const url = URL.createObjectURL(file)
  try {
    if (kind === "image") {
      const image = new Image()
      image.src = url
      await image.decode()
      return { width: image.naturalWidth, height: image.naturalHeight }
    }
    const element = document.createElement(kind)
    await new Promise((resolve, reject) => {
      element.preload = "metadata"
      element.onloadedmetadata = resolve
      element.onerror = () => reject(Error(`Cannot decode ${file.name}`))
      element.src = url
    })
    if (!Number.isFinite(element.duration) || !element.duration) throw Error("Invalid media duration")
    return { duration: element.duration, width: element.videoWidth, height: element.videoHeight, hasAudio: true }
  } finally { URL.revokeObjectURL(url) }
}

async function importAsset(native, asset, file) {
  if (!file) return asset
  if (typeof file === "string") throw Error("Choose individual files on Android.")
  if (!file.size) throw Error("Empty file")
  const kind = extension[file.type] || file.type.split("/")[1] || file.name.split(".").pop().toLowerCase()
  const name = uuid() + "." + (formats.has(kind) ? kind : "bin")
  const info = await metadata(file)
  let offset = 0
  try {
    while (offset < file.size) {
      const bytes = new Uint8Array(await file.slice(offset, offset + 384 * 1024).arrayBuffer())
      let text = ""
      for (let start = 0; start < bytes.length; start += 16384)
        text += String.fromCharCode(...bytes.subarray(start, start + 16384))
      const next = await native("write", { name, offset, data: btoa(text) })
      if (next !== offset + bytes.length || next === offset) throw Error("Incomplete import")
      offset = next
    }
  } catch (error) {
    await native("discard", { name }).catch(() => {})
    throw error
  }
  return { ...asset, ...info, media: name, mime: file.type || asset.mime }
}

export function preview(record) {
  const { revision, width, height, duration } = record.video
  return { revision, width, height, duration }
}

export function replace(record, clips, history = true) {
  check(clips)
  if (history) {
    record.undo = [...record.undo.slice(-39), record.clips]
    record.redo = []
  }
  record.clips = clips
  const size = sources(record.video).find((item) => item.width && !item.reference)
  const ratio = Math.min(1, 1920 / Math.max(size?.width || 1, size?.height || 1))
  const even = (value) => Math.max(2, Math.round(value * ratio / 2) * 2)
  Object.assign(record.video, {
    revision: uuid(), duration: duration(clips), time: Date.now(),
    width: record.video.width || even(size?.width || 1280),
    height: record.video.height || even(size?.height || 720),
  })
}

export function library(native) {
  let state, saving = Promise.resolve()
  function write(operation) {
    const pending = saving.then(async () => {
      const next = structuredClone(state)
      const value = await operation(next)
      await set(key, next)
      state = next
      return structuredClone(value)
    })
    saving = pending.catch(() => {})
    return pending
  }
  function group(data, project) {
    let pool = data.pools.find((item) => item.project === project)
    if (!pool) {
      pool = { key: uuid(), project, items: [] }
      data.pools.push(pool)
    }
    return pool
  }
  async function attach(items, files) {
    for (const item of items) {
      if (files[item.id]) Object.assign(item, await importAsset(native, item, files[item.id]))
      delete item.file
      if (item.media) item.src = media(item.media)
    }
  }
  const read = (id) => structuredClone(state.records[id])
  const persist = (input, files, layers = []) => write(async (data) => {
    const video = structuredClone(input)
    delete video.threadId
    const record = data.records[video.id] ??= { clips: [], undo: [], redo: [] }
    const assets = sources(video)
    await attach(assets, files)
    if (video.project) {
      const pool = group(data, video.project)
      for (const item of assets) if (item.media && !pool.items.some((asset) => asset.media === item.media)) pool.items.push(item)
    }
    record.video = video
    if (!video.revision) {
      const clips = [...assemble(assets), ...layers]
      if (clips.length) replace(record, clips, false)
    }
    return video
  })
  return {
    read, write, save: (input, files) => persist(input, files),
    async open() {
      state = await get(key) || { records: {}, pools: [], styles: [] }
      const videos = Object.values(state.records).map((record) => record.video).sort((left, right) => right.time - left.time)
      return structuredClone({ root: "Spliceleaf", videos, pools: state.pools, warnings: [] })
    },
    async sample() {
      const assets = [
        { id: uuid(), name: "Orbit.mp4", mime: "video/mp4", reference: false, note: "" },
        { id: uuid(), name: "Palette.png", mime: "image/png", reference: true, note: "Use peach highlights on midnight blue." },
      ]
      const files = {}
      for (const asset of assets) {
        const response = await fetch("./" + asset.name)
        if (!response.ok) throw Error("Missing sample: " + asset.name)
        files[asset.id] = new File([await response.blob()], asset.name, { type: asset.mime })
      }
      const title = layer(null, .2, 1, "Orbit")
      title.duration = 5.6
      Object.assign(title.typography, { size: 134, color: "#fff1dc" })
      return persist({ id: uuid(), title: "Orbit · Sample", project: "", time: Date.now(), messages: [
        { role: "user", text: "Make a six-second title sequence. Match the warm palette.", assets },
        { role: "assistant", text: "Sample cut • Try changing the title in Edit timeline, or ask for a different ending.", assets: [] },
      ] }, files, [title])
    },
    async timeline(id, change) {
      if (!change) {
        const record = read(id)
        return { clips: record.clips, revision: record.video.revision, canUndo: !!record.undo.length, canRedo: !!record.redo.length }
      }
      return write((data) => {
        const record = data.records[id]
        if (change.revision !== record.video.revision) throw Error("Timeline changed. Reopen this edit.")
        let selectedId
        if (["undo", "redo"].includes(change.action)) {
          const stack = record[change.action]
          if (!stack.length) throw Error("No more history")
          record[change.action === "undo" ? "redo" : "undo"].push(record.clips)
          replace(record, stack.pop(), false)
        } else {
          const result = edit(record.clips, change, sources(record.video))
          selectedId = result.selectedId
          replace(record, result.clips)
        }
        return { preview: preview(record), selectedId }
      })
    },
    variation: (id) => write((data) => {
      const record = structuredClone(data.records[id])
      delete record.receipt
      record.video.id = uuid()
      record.video.title += " · Variation"
      record.video.time = Date.now()
      for (const thread of record.video.threads || []) thread.id = uuid()
      data.records[record.video.id] = record
      return record.video
    }),
    trashVideo: (id) => write((data) => { delete data.records[id] }),
    pools: async () => structuredClone(state.pools),
    pool: (project, items, files) => write(async (data) => {
      await attach(items, files)
      group(data, project).items.push(...items)
      return data.pools
    }),
    changeProject: (name, next) => write((data) => {
      if (next && data.pools.some((pool) => pool.project === next)) throw Error("Project exists")
      if (next) group(data, name).project = next
      else data.pools = data.pools.filter((pool) => pool.project !== name)
      for (const [id, record] of Object.entries(data.records)) if (record.video.project === name) {
        if (next) record.video.project = next
        else delete data.records[id]
      }
      for (const style of data.styles) if (style.project === name) style.project = next || undefined
      return data.pools
    }),
    trashMedia: (name, file) => write((data) => {
      const pool = group(data, name)
      pool.items = pool.items.filter((asset) => asset.media !== file)
      return data.pools
    }),
    changeMedia: (name, ids, change) => write((data) => {
      const pool = group(data, name)
      const from = change.sourceVideo ? sources(data.records[change.sourceVideo].video) : pool.items
      const selected = from.filter((asset) => ids.includes(asset.id) || ids.includes(asset.media))
      if (!change.copy && !change.sourceVideo) pool.items = pool.items.filter((asset) => !selected.includes(asset))
      if (change.to !== null) for (const item of selected) group(data, change.to).items.push({
        ...item, id: change.copy ? uuid() : item.id, name: change.title || item.name,
      })
      return data.pools
    }),
    styles: async () => structuredClone(state.styles),
    saveStyle: (style, files) => write(async (data) => {
      const entry = { ...style, id: style.id || uuid(), version: uuid() }
      await attach(entry.assets || [], files)
      data.styles = [entry, ...data.styles.filter((item) => item.id !== entry.id)]
      return entry
    }),
    changeStyle: (id, next) => write((data) => {
      if (!next) data.styles = data.styles.filter((item) => item.id !== id)
      else data.styles.find((item) => item.id === id).name = next
    }),
  }
}
