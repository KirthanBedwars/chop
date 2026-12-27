import { library, media, preview, replace, sources, threads, uuid } from "./storage.mjs"
import { edit, layer } from "./timeline.mjs"

function menu(items) {
  return new Promise((resolve) => {
    const dialog = document.createElement("dialog")
    dialog.className = "android-menu"
    let selection = null
    const add = (item) => {
      const button = document.createElement(item.header ? "strong" : "button")
      if (item.label === "-") return dialog.append(document.createElement("hr"))
      button.textContent = [item.label, item.sublabel].filter(Boolean).join(" · ")
      button.disabled = item.enabled === false
      if (item.checked) button.setAttribute("aria-current", "true")
      if (!item.header) button.onclick = () => {
        selection = item.children ? menu(item.children) : item.id
        dialog.close()
      }
      dialog.append(button)
    }
    items.forEach(add)
    add({ label: "Cancel", id: null })
    dialog.onclick = (event) => { if (event.target === dialog) dialog.close() }
    dialog.onclose = () => { dialog.remove(); resolve(selection) }
    document.body.append(dialog)
    dialog.showModal()
  })
}

function instructions(record, conversation) {
  return [
    'You edit a local timeline. Respond with JSON only: {"message":"summary","operations":[]}. Use seconds. No code or external tools.',
    'Operations: {"action":"split","id":"clip id","at":seconds}, {"remove":{"start":seconds,"end":seconds}}, {"title":"text","start":seconds,"duration":seconds}, {"id":"clip id","text":"replacement"}, {"id":"clip id","effects":{"speed":0.5-2,"muted":true,"gain":0-200,"brightness":-100 to 100,"zoom":100-300,"zoomEnd":100-300}}. Omit unchanged fields. Only use supplied IDs. For questions give an empty list. Media is not visible to you.',
    JSON.stringify(record.clips.map(({ id, kind, name, start, duration, effects }) => ({ id, kind, name, start, duration, effects }))),
    JSON.stringify(conversation.slice(-6).map(({ role, text, assets }) => ({ role, text, notes: assets.map(({ name, note, range }) => ({ name, note, range })) }))),
  ].join("\n")
}

function planned(clips, operations) {
  if (!Array.isArray(operations) || operations.length > 50) throw Error("Invalid edit plan")
  const limits = { speed: [.5, 2], gain: [0, 200], brightness: [-100, 100], zoom: [100, 300], zoomEnd: [100, 300] }
  for (const operation of operations) {
    const { id, title, start, duration, text, effects, remove, action, at } = operation
    const target = clips.find((item) => item.id === id)
    if (typeof title === "string" && Number.isFinite(start) && Number.isFinite(duration)) {
      clips = [...clips, { ...layer(null, start, 1 + Math.max(0, ...clips.map((item) => item.track)), title), duration }]
    } else if (remove) clips = edit(clips, { remove }).clips
    else if (target && action === "split") clips = edit(clips, { action, id, at }).clips
    else if (target?.kind === "text" && typeof text === "string") clips = edit(clips, { id, text }).clips
    else if (target?.effects && effects) {
      for (const [key, value] of Object.entries(effects)) {
        if (key === "muted" && typeof value === "boolean") continue
        if (!Object.hasOwn(limits, key) || !Number.isFinite(value) || value < limits[key][0] || value > limits[key][1])
          throw Error("Unsupported effect")
      }
      clips = edit(clips, { action: "effects", id, values: { ...target.effects, ...effects } }).clips
    } else throw Error("Unsupported edit")
  }
  return clips
}

function subtitleText(clips, track, format) {
  const stamp = (seconds) => new Date(Math.round(seconds * 1000)).toISOString().slice(11, 23).replace(".", format === "srt" ? "," : ".")
  return (format === "vtt" ? "WEBVTT\n\n" : "") + clips.filter((clip) => clip.track === track && clip.kind === "text")
    .sort((left, right) => left.start - right.start)
    .map((clip, index) => `${index + 1}\n${stamp(clip.start)} --> ${stamp(clip.start + clip.duration)}\n${clip.text}\n`).join("\n")
}

function channel() {
  const listeners = new Set()
  return {
    subscribe: (listener) => { listeners.add(listener); return () => listeners.delete(listener) },
    send: (...args) => listeners.forEach((listener) => listener(...structuredClone(args))),
  }
}

export function workspace(native) {
  const { read, write, ...store } = library(native)
  const jobs = new Map(), speech = new Map()
  const progress = channel(), preferences = channel()
  const movie = (id) => {
    const record = read(id)
    return { ...preview(record), clips: record.clips }
  }
  async function ask(id, provider, model, effort, threadId = id) {
    const token = uuid()
    jobs.set(id, token)
    const active = () => jobs.get(id) === token
    try {
      const record = read(id)
      const conversation = threads(record.video).find((thread) => thread.id === threadId).messages
      const last = conversation.at(-1)
      const mode = last.text.trim() ? localStorage.androidAgent || await menu([
        { label: provider === "claude" ? "Claude" : "Codex", header: true },
        { label: "Use API key", id: "api" }, { label: "Run in Termux", id: "termux" },
        { label: "Keep local · edit manually", id: "local" },
      ]) : "local"
      if (!active() || !mode) return
      let message = record.clips.length ? "Saved locally. Open Edit timeline to adjust the cut." : "Saved locally. Attach a video or image to start a timeline."
      let clips
      if (mode !== "local") {
        const response = await native("agent", { provider, model, termux: mode === "termux", prompt: instructions(record, conversation) })
        if (!active()) return
        let plan
        try { plan = JSON.parse(response.trim().replace(/^```(?:json)?\s*|\s*```$/g, "")) }
        catch { throw Error(response.slice(0, 500) || "Agent returned no edit plan") }
        if (typeof plan.message !== "string") throw Error("No edit summary")
        message = plan.message
        if (plan.operations?.length) {
          clips = planned(record.clips, plan.operations)
          if (!await menu([{ label: message, header: true }, { label: `Apply ${plan.operations.length} edit(s)`, id: "apply" }])) return
        }
      }
      if (!active()) return
      const result = await write((data) => {
        const current = data.records[id]
        if (!active() || current.video.revision !== record.video.revision) throw Error("Timeline changed")
        if (clips) replace(current, clips)
        const conversation = threads(current.video).find((thread) => thread.id === threadId).messages
        const reply = { role: "assistant", provider, text: message, assets: [] }
        conversation.push(reply)
        return { threadId, conversation, provider, preview: preview(current), message: reply }
      })
      if (active()) { jobs.delete(id); progress.send(id, result) }
    } catch (error) {
      if (active()) { jobs.delete(id); progress.send(id, { threadId, provider, error: error.message }) }
    } finally {
      if (active()) { jobs.delete(id); progress.send(id, { released: true }) }
    }
  }
  let exporting
  async function lastExport(id, action) {
    const record = read(id)
    if (!record?.receipt) return null
    if (action) {
      try { await native("openExport", { project: id, share: action === "reveal" }) }
      catch { throw Error("Couldn’t open the saved file. Check that it still exists and you have a video player installed.") }
    }
    return { name: record.receipt.name, current: record.video.revision === record.receipt.revision }
  }
  async function exportVideo(id) {
    if (exporting) throw Error("Finish the current export first.")
    const token = uuid()
    const composition = movie(id)
    const name = read(id).video.title.replace(/[\\/]/g, "-").replace(/\.(mp4|mov|webm)$/i, "") + ".mp4"
    exporting = { id, token }
    progress.send(id, { exporting: true, preparing: true })
    try {
      await native("export", { ...composition, project: id, name }, token, (percent) => {
        progress.send(id, { exporting: true, percent })
      })
      await write((data) => {
        if (data.records[id]) data.records[id].receipt = { name, revision: composition.revision }
      })
      progress.send(id, { exporting: false, exported: name })
      return true
    } catch (error) {
      progress.send(id, { exporting: false, exportError: error.message })
      return false
    } finally { exporting = undefined }
  }
  async function openSettings() {
    const choices = ["system", "light", "dark"]
    const value = await menu([
      { label: "Appearance", header: true },
      ...choices.map((id) => ({ id, label: id[0].toUpperCase() + id.slice(1), checked: document.documentElement.dataset.appearance === id })),
      { label: "Chat editing", header: true },
      ...["ask", "local", "api", "termux"].map((id, index) => ({ id, label: ["Ask each time", "Local only", "API key", "Termux"][index], checked: (localStorage.androidAgent || "ask") === id })),
      { label: "Forget session keys", id: "forget" }, { label: "Open previous editor and drafts", id: "legacy" },
      { label: "Getting started", id: "guide" },
    ])
    if (!value) return
    if (choices.includes(value)) preferences.send("theme", value)
    else if (value === "guide") preferences.send("guide")
    else if (["forget", "legacy"].includes(value)) await native(value)
    else localStorage.androidAgent = value === "ask" ? "" : value
  }
  const unavailable = async () => { throw Error("Not available on Android. Import a local file instead.") }
  return {
    ...store, menu, ask, exportVideo, openSettings,
    mobile: { media, movie, player: (id) => `./player.html#${id}` },
    onPreference: preferences.subscribe, progress: progress.subscribe,
    preference: (key, value) => { if (key !== "state") preferences.send(key, value) },
    active: async () => ({}), restart: () => location.reload(),
    models: async () => ({ codex: {}, claude: {}, models: [{ slug: "gpt-4.1-mini", levels: [] }], claudeModels: [{ slug: "claude-sonnet-4-5", levels: [] }] }),
    tools: async () => ({ Codex: true, "Claude Code": true }),
    fileIdentity: (file) => `${file.name}:${file.size}:${file.lastModified}`,
    async stop(id) {
      if (exporting?.id === id) return native("cancel", { target: exporting.token })
      jobs.delete(id)
      progress.send(id, { released: true })
    },
    async transcribe(id, file) {
      const source = sources(read(id).video).find((asset) => asset.media === file)
      const token = uuid()
      speech.set(id, token)
      try {
        const transcript = await native("speech", { media: file, durationMs: Math.round(source.duration * 1000) })
        return speech.get(id) === token ? transcript : []
      } finally { if (speech.get(id) === token) speech.delete(id) }
    },
    stopSpeech: async (id) => { speech.delete(id) },
    subtitles: (id, track, format) => native("subtitles", { name: read(id).video.title + "." + format, text: subtitleText(movie(id).clips, track, format) }),
    async peaks(id, name) {
      const file = await fetch(media(name))
      if (Number(file.headers.get("content-length")) > 32000000) return []
      const audio = await new OfflineAudioContext(1, 1, 8000).decodeAudioData(await file.arrayBuffer())
      const data = audio.getChannelData(0)
      const peaks = new Array(Math.ceil(data.length / 400)).fill(0)
      data.forEach((value, index) => { const bin = Math.floor(index / 400); peaks[bin] = Math.max(peaks[bin], Math.abs(value)) })
      return peaks
    },
    async poster(id) {
      const clip = movie(id).clips.find((clip) => ["video", "image"].includes(clip.kind))
      if (!clip) return
      if (clip.kind === "image") return media(clip.media)
      const element = document.createElement("video")
      element.src = media(clip.media)
      element.currentTime = clip.offset + .01
      await new Promise((resolve, reject) => { element.onseeked = resolve; element.onerror = reject })
      const canvas = document.createElement("canvas")
      canvas.width = 320
      canvas.height = 320 * element.videoHeight / element.videoWidth
      canvas.getContext("2d").drawImage(element, 0, 0, canvas.width, canvas.height)
      return canvas.toDataURL("image/jpeg")
    },
    async mediaDetails(name, project, projects) {
      const target = await menu([{ label: "Move " + name, header: true }, ...projects.map((id) => ({ id, label: id || "Global media", checked: id === project }))])
      return target === null ? null : { to: target }
    },
    styleImage: async (id, name) => (await fetch(media(name))).arrayBuffer(),
    styleSuggestions: async (id, refresh) => refresh ? unavailable() : [],
    illustrate: unavailable, download: unavailable, folders: unavailable, downloadStorage: async () => [],
    lastExport, deliver: async () => false, suggestTitle: async () => false,
    openLink: async () => false, output: async () => false, choose: async () => false,
    reveal: async () => "Android stores projects privately. Use Export to save a copy.",
    showProject: async () => "Open Project media to browse files on Android.",
  }
}
