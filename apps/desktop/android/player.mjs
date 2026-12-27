const id = location.hash.slice(1)
const { clips, width, height, duration } = parent.chop.mobile.movie(id)
const stage = document.querySelector("main")
stage.style.width = width + "px"
stage.style.height = height + "px"
const resize = () => { stage.style.transform = `scale(${innerWidth / width})` }
resize()
addEventListener("resize", resize)
let time = 0, speed = 1, muted = false, paused = true, sequence = 0, last = 0
const send = (type, props) => parent.postMessage({ type, ...props }, location.origin)
const layers = clips.slice().sort((left, right) => left.track - right.track).map((clip) => {
  const node = document.createElement(({ text: "div", image: "img" })[clip.kind] || clip.kind)
  if (clip.kind === "text") {
    const { font, size, color, weight } = clip.typography
    node.textContent = clip.text
    Object.assign(node.style, { fontFamily: font, fontSize: size + "px", color, fontWeight: weight })
  } else {
    node.onerror = () => send("missing", { name: clip.name })
    node.playsInline = true
    node.preload = "metadata"
    node.src = parent.chop.mobile.media(clip.media)
    node.onloadedmetadata = () => paint(true)
  }
  stage.append(node)
  return { clip, node }
})
function zoom(effects, local, length) {
  let left = { at: 0, zoom: effects.zoom }
  for (const right of [...effects.keyframes, { at: length, zoom: effects.zoomEnd }]) {
    if (local <= right.at) return (left.zoom + (right.zoom - left.zoom) * (local - left.at) / Math.max(.001, right.at - left.at)) / 100
    left = right
  }
  return left.zoom / 100
}
function paint(force = false) {
  for (const { clip, node } of layers) {
    const local = time - clip.start
    const remaining = clip.duration - local
    node.hidden = local < 0 || remaining < 0 || (remaining === 0 && time < duration)
    if (node.hidden) { if (!node.paused) node.pause?.(); continue }
    const effects = clip.effects
    if (clip.position) {
      const { x, y, scale } = clip.position
      node.style.transform = `translate(${x}px,${y}px) scale(${scale * (effects ? zoom(effects, local, clip.duration) : 1)})`
    }
    if (!effects) continue
    const fade = (start, end) => Math.max(0, Math.min(1, start ? local / start : 1, end ? remaining / end : 1))
    const opacity = fade(effects.enter, effects.exit)
    node.style.filter = `brightness(${100 + effects.brightness}%) contrast(${effects.contrast}%) saturate(${effects.saturation}%)`
    node.style.opacity = opacity
    stage.style.backgroundColor = ({ Black: "black", White: "white", Warm: "#ffb373" })[effects.transition]
    node.muted = muted || effects.muted
    node.volume = Math.min(1, effects.gain / 100 * fade(effects.fadeIn, effects.fadeOut))
    node.playbackRate = speed * clip.rate
    const sourceTime = clip.offset + local * clip.rate
    if (node.readyState && (force || Math.abs(node.currentTime - sourceTime) > .18)) node.currentTime = sourceTime
    if (paused) node.pause()
    else if (node.paused && !node.ended) node.play().catch((error) => {
      if (error.name !== "AbortError") send("missing", { name: clip.name })
    })
  }
  send("time", { time, paused, sequence })
}
function tick(now) {
  if (paused) return
  time = Math.min(duration, time + Math.max(0, now - last) * speed / 1000)
  last = now
  if (time >= duration) paused = true
  paint()
  if (!paused) requestAnimationFrame(tick)
}
addEventListener("message", (event) => {
  if (event.source !== parent) return
  const data = event.data
  const { type, value, name, request } = data
  const layer = layers.find(({ clip }) => clip.domId === name)
  if (type === "measure") {
    const box = layer?.node.getBoundingClientRect()
    const scale = width / innerWidth
    const rect = box && { x: box.x * scale, y: box.y * scale, width: box.width * scale, height: box.height * scale }
    return send("bounds", { request, rect })
  }
  if (type === "transform" && layer) layer.clip.position = { x: data.x, y: data.y, scale: data.scale }
  if (type === "mute") muted = value
  if (type === "speed") speed = value
  if (type === "pause" || type === "seek") paused = true
  if (type === "seek" || type === "replay") { time = data.time; sequence = data.sequence }
  if (type === "toggle" || type === "replay") {
    if (time >= duration) time = 0
    const start = paused
    paused = type === "toggle" && !paused
    if (!paused && start) { last = performance.now(); requestAnimationFrame(tick) }
  }
  paint(type === "seek" || type === "replay" || type === "toggle")
})
addEventListener("click", () => send("surface"))
addEventListener("keydown", ({ code, ctrlKey, altKey, shiftKey, metaKey, repeat }) =>
  send("playerKey", { code, ctrlKey, altKey, shiftKey, metaKey, repeat }))
send("ready")
paint(true)
