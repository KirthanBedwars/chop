import assert from "node:assert/strict"
import test from "node:test"
import { assemble, duration, edit, zoomAt } from "./timeline.mjs"

const video = { id: "shot", name: "shot.mp4", mime: "video/mp4", duration: 6, media: "shot.mp4" }
const audio = { ...video, id: "mix", mime: "audio/mp4", media: "mix.m4a" }

test("references stay off the timeline; audio starts alongside video", () => {
  const clips = assemble([video, audio, { ...video, reference: true }, video])
  assert.deepEqual(clips.map((clip) => [clip.track, clip.start]), [[0, 0], [1, 0], [0, 6]])
})
test("splits preserve source offsets at double speed and leave history intact", () => {
  const before = assemble([video, video])
  const { id, effects } = before[0]
  const faster = edit(before, { id, action: "effects", values: { ...effects, speed: 2 } }).clips
  const after = edit(faster, { id, action: "split", at: 2 }).clips
  assert.deepEqual(after.map((clip) => [clip.start, clip.duration, clip.offset]), [[0, 2, 0], [2, 1, 4], [3, 6, 0]])
  assert.equal(duration(before), 12)
  assert.throws(() => edit(faster, { id, duration: 4 }))
})
test("transcript removal closes the same gap on both tracks", () => {
  const result = edit(assemble([video, audio]), { transcript: { mode: "remove", media: video.media, start: 1, end: 4 } })
  assert.equal(duration(result.clips), 3)
  assert.equal(result.clips.filter((clip) => clip.offset === 4 && clip.start === 1).length, 2)
})
test("a title can be added, moved, edited and deleted", () => {
  const added = edit(assemble([video]), { add: { start: 1 } }, [])
  const id = added.selectedId
  const changed = edit(added.clips, { id, text: "Scene", start: 2 })
  assert.equal(changed.clips[1].name, "Scene")
  assert.equal(edit(changed.clips, { id, action: "delete" }).clips.length, 1)
})
test("ripple deletion preserves unselected gaps and unrelated tracks", () => {
  const clips = assemble([video, video, video, video, audio, audio])
  const result = edit(clips, { action: "selection", ids: [clips[0].id, clips[2].id], ripple: true })
  assert.deepEqual(result.clips.map((clip) => clip.start), [0, 6, 0, 6])
})
test("a split preserves the zoom curve and does not add a transition", () => {
  const [clip] = assemble([video])
  Object.assign(clip.effects, { keyframes: [{ at: .5, zoom: 200 }], fadeIn: .3, exit: .4 })
  const { clips } = edit([clip], { action: "split", id: clip.id, at: 1.5 })
  assert.equal(clips[0].effects.zoomEnd, 150)
  assert.equal(clips[1].effects.zoom, 150)
  assert.equal(zoomAt(clips[1].effects, 1 / 3), 200)
  assert.equal(clips[1].effects.fadeIn, 0)
  assert.equal(clips[0].effects.exit, 0)
  assert.equal(clips[1].effects.exit, .4)
})
test("invalid transform does not replace a saved frame", () => {
  const [clip] = assemble([video])
  assert.throws(() => edit([clip], { id: clip.id, position: { x: 0, y: 0, scale: -1 } }))
  assert.equal(clip.position.scale, 1)
})
