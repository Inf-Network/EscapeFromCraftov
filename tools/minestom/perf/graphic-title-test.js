const assert = require('node:assert/strict')
const test = require('node:test')
const { detector, javaGlyphs } = require('./graphic-title')
const inspect = detector({ images: { panel_vitals: [0xce002], panel_weapon: [0xce08c] }, center: { crosshair_1: [0xce003] } })
const panel = 'betterhud:hud_craftov_hud_image'
const reticle = 'betterhud:hud_craftov_crosshair_image'
const [a, b, c] = [0xce002, 0xce08c, 0xce003].map(code => String.fromCodePoint(code))

test('modified UTF-8 glyphs survive NBT decoding without moving the next field', () => {
  const raw = Buffer.from('0006edabb8edb0820102', 'hex')
  const bytes = javaGlyphs(raw)
  assert.equal(bytes.length, raw.length)
  assert.equal(bytes.subarray(2, 8).toString(), a + '  ')
  assert.equal(bytes.readUInt16BE(8), 258)
  assert.equal(raw.toString('hex'), '0006edabb8edb0820102')
})

test('require exact sprites in the correct font and respect inherited styles', () => {
  const title = { font: panel, text: a, extra: [{ text: b }, { text: c, font: reticle }] }
  assert.deepEqual(inspect(title), { panels: true, reticle: true })
  assert.deepEqual(inspect({ ...title, font: reticle }), { panels: false, reticle: true })
  assert.deepEqual(inspect({ ...title, text: c }), { panels: false, reticle: true })
  assert.deepEqual(inspect([{ text: a + b + c, font: panel }, { text: a, font: reticle }]), { panels: true, reticle: false })
  assert.deepEqual(inspect([{ font: panel, text: '�' }, { font: reticle, text: '�' }]), { panels: false, reticle: false })
})
