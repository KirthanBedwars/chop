const end = (clip) => clip.start + clip.duration
export const duration = (clips) => Math.max(0, ...clips.map(end))
const valid = (number) => Number.isFinite(number) && number >= 0 && number < 86400
const identity = () => {
  const id = crypto.randomUUID()
  return { id, domId: id }
}

export function layer(asset, start, track, text = "Title") {
  const kind = asset?.mime?.split("/")[0] ?? "text"
  const timed = kind === "video" || kind === "audio"
  if (timed && !asset.duration) throw Error("This media has no readable duration.")
  return {
    ...identity(), kind, start, track, duration: timed ? asset.duration : 3,
    name: asset?.name ?? text, text: asset ? null : text, media: asset?.media,
    offset: 0, sourceIn: 0, rate: 1, sourceLength: asset?.duration,
    canSplit: true, limit: timed ? asset.duration : 0, hasAudio: asset?.hasAudio,
    position: kind === "audio" ? null : { x: 0, y: 0, scale: 1 },
    typography: asset ? undefined : { font: "system-ui", size: 60, color: "#ffffff", weight: "700" },
    effects: timed ? {
      speed: 1, gain: 100, muted: false, brightness: 0, contrast: 100, saturation: 100,
      fadeIn: 0, fadeOut: 0, enter: 0, exit: 0, zoom: 100, zoomEnd: 100,
      transition: "Black", keyframes: [],
    } : undefined,
  }
}

export function assemble(assets) {
  const clips = []
  let visual = 0, audio = 0
  for (const asset of assets) {
    if (asset.reference || !asset.media || !/^(video|image|audio)\//.test(asset.mime)) continue
    const sound = asset.mime.startsWith("audio/")
    const clip = layer(asset, sound ? audio : visual, sound ? 1 : 0)
    if (sound) audio = end(clip)
    else visual = end(clip)
    clips.push(clip)
  }
  return clips
}

export function zoomAt(effects, fraction) {
  let left = { at: 0, zoom: effects.zoom }
  for (const right of [...effects.keyframes, { at: 1, zoom: effects.zoomEnd }]) {
    if (fraction <= right.at) {
      const progress = (Math.max(0, fraction) - left.at) / Math.max(1e-9, right.at - left.at)
      return left.zoom + progress * (right.zoom - left.zoom)
    }
    left = right
  }
  return effects.zoomEnd
}

function slice(clip, from, to) {
  const offset = clip.offset + (from - clip.start) * clip.rate
  const result = { ...clip, offset, sourceIn: offset, start: from, duration: to - from }
  if (clip.effects) {
    const first = (from - clip.start) / clip.duration
    const last = (to - clip.start) / clip.duration
    result.effects = {
      ...clip.effects,
      zoom: zoomAt(clip.effects, first), zoomEnd: zoomAt(clip.effects, last),
      keyframes: clip.effects.keyframes.filter(({ at }) => at > first && at < last)
        .map(({ at, zoom }) => ({ at: (at - first) / (last - first), zoom })),
      ...(from > clip.start ? { enter: 0, fadeIn: 0 } : {}),
      ...(to < end(clip) ? { exit: 0, fadeOut: 0 } : {}),
    }
  }
  return result
}

function ripple(clips, start, until) {
  if (!valid(start) || !valid(until) || until <= start) throw Error("Invalid selection")
  return clips.flatMap((clip) => {
    if (end(clip) <= start) return [clip]
    if (clip.start >= until) return [{ ...clip, start: clip.start - (until - start) }]
    const kept = []
    if (clip.start < start) kept.push(slice(clip, clip.start, start))
    if (end(clip) > until) kept.push({ ...slice(clip, until, end(clip)), ...identity(), start })
    return kept
  })
}

export function check(clips) {
  for (const clip of clips) {
    if (clip.position && (!Number.isFinite(clip.position.scale) || clip.position.scale <= 0 ||
        !Number.isFinite(clip.position.x) || !Number.isFinite(clip.position.y)))
      throw Error("Enter a positive scale and valid X and Y coordinates.")
    if (!valid(clip.start) || !valid(clip.offset) || !valid(end(clip)) || clip.duration < 0.001 ||
        !Number.isInteger(clip.track) || clip.track < 0 || clip.track > 999 ||
        !Number.isFinite(clip.rate) || clip.rate < 0.5 || clip.rate > 2 ||
        (clip.limit && clip.offset + clip.duration * clip.rate > clip.limit + 0.01))
      throw Error("The edit exceeds the available source or timeline.")
  }
  return clips
}

export function edit(original, change, assets) {
  let clips = structuredClone(original)
  const target = clips.find((item) => item.id === change.id)
  let selectedId = target?.id
  if (change.add) {
    const asset = assets.find((item) => item.id === change.add.assetId)
    if (change.add.assetId && !asset) throw Error("Missing source")
    const added = layer(asset, change.add.start, 1 + Math.max(-1, ...clips.map((item) => item.track)))
    selectedId = added.id
    clips.push(added)
  } else if (change.transcript) {
    const { media, start, end: until, mode } = change.transcript
    if (mode === "insert") {
      const asset = assets.find((item) => item.media === media)
      if (!asset) throw Error("Missing source")
      const added = slice(layer(asset, 0, 0), start, until)
      added.start = duration(clips)
      clips.push(added)
      selectedId = added.id
    } else {
      const matched = clips.filter((item) => item.media === media && item.offset <= start && item.offset + item.duration * item.rate >= until)
      if (matched.length !== 1) throw Error("Select a unique source range")
      const clip = matched[0]
      clips = ripple(clips, clip.start + (start - clip.offset) / clip.rate, clip.start + (until - clip.offset) / clip.rate)
    }
  } else if (change.remove) clips = ripple(clips, change.remove.start, change.remove.end)
  else if (change.action === "moveGroup") {
    for (const item of clips) if (change.ids.includes(item.id)) item.start += change.delta
  } else if (change.action === "selection") {
    const removed = clips.filter((item) => change.ids.includes(item.id))
    clips = clips.filter((item) => !change.ids.includes(item.id))
    if (change.ripple) for (const item of clips) {
      const ranges = removed.filter((cut) => cut.track === item.track && end(cut) <= item.start)
        .sort((left, right) => left.start - right.start)
      let until = 0
      for (const cut of ranges) {
        item.start -= Math.max(0, end(cut) - Math.max(until, cut.start))
        until = Math.max(until, end(cut))
      }
    }
  } else if (!target) throw Error("Select a clip first")
  else switch (change.action) {
    case "split": {
      if (change.at <= target.start || change.at >= end(target)) throw Error("Split inside the clip")
      const right = { ...slice(target, change.at, end(target)), ...identity() }
      clips.splice(clips.indexOf(target), 1, slice(target, target.start, change.at), right)
      selectedId = right.id
      break
    }
    case "delete": clips = clips.filter((item) => item !== target); break
    case "type":
      for (const item of clips) if (item === target || (change.track && item.track === target.track && item.kind === "text"))
        item.typography = { ...change.values, weight: String(change.values.weight) }
      break
    case "effects": {
      const delta = target.duration * (target.rate / change.values.speed - 1)
      for (const item of clips) if (item.track === target.track && item.start >= end(target)) item.start += delta
      target.duration += delta
      target.rate = change.values.speed
      target.effects = structuredClone(change.values)
      break
    }
    case "reorder": {
      const other = clips.find((item) => item.id === change.otherId)
      if (!other) throw Error("Missing adjacent clip")
      const [first, last] = [target, other].sort((left, right) => left.start - right.start)
      const start = first.start
      first.start = end(last) - first.duration
      last.start = start
      break
    }
    default:
      if (change.all && typeof change.text === "string" && target.kind === "text") {
        for (const item of clips.filter((item) => item.text === target.text)) {
          item.text = change.text
          item.name = change.text.slice(0, 60)
        }
      }
      for (const key of ["start", "duration", "offset", "track", "text", "position"]) if (key in change) target[key] = change[key]
      target.sourceIn = target.offset
      if (target.text !== null) target.name = target.text.slice(0, 60)
  }
  return { clips: check(clips), selectedId }
}
