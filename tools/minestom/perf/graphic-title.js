// Identify the actual exported sprites in a received title, including nested font changes.
// Only the local benchmark uses this copy of the packet. Never mutate the client input.
const PANEL = 'betterhud:hud_craftov_hud_image'
const RETICLE = 'betterhud:hud_craftov_crosshair_image'

function javaGlyphs (raw) {
  // Java NBT uses modified UTF-8. Keep string lengths intact for the ordinary NBT reader:
  // turn each six-byte surrogate pair into a four-byte scalar followed by two spaces.
  const data = raw.toString('latin1').replace(/\xed[\xa0-\xaf][\x80-\xbf]\xed[\xb0-\xbf][\x80-\xbf]/g, pair => {
    const high = (pair.charCodeAt(1) & 15) * 64 + (pair.charCodeAt(2) & 63)
    const low = (pair.charCodeAt(4) & 15) * 64 + (pair.charCodeAt(5) & 63)
    const point = 0x10000 + high * 1024 + low
    if (point < 0xce000 || point >= 0xcf000) return pair
    return Buffer.from(String.fromCodePoint(point) + '  ').toString('latin1')
  })
  return Buffer.from(data, 'latin1')
}

function detector (atlas) {
  const hp = String.fromCodePoint(atlas.images.panel_vitals[0])
  const hand = String.fromCodePoint(atlas.images.panel_weapon[0])
  const cross = new Set(Object.entries(atlas.center).filter(([key]) => /^crosshair_\d+$/.test(key))
    .map(([, [code]]) => String.fromCodePoint(code)))
  return function inspect (component) {
    let left = false, right = false, center = false
    function visit (part, inherited) {
      if (Array.isArray(part)) {
        for (const child of part) visit(child, inherited)
      } else if (typeof part === 'string') {
        if (inherited === PANEL) {
          left ||= part.includes(hp)
          right ||= part.includes(hand)
        } else if (inherited === RETICLE) center ||= [...part].some(ch => cross.has(ch))
      } else if (part && typeof part === 'object') {
        const font = part.font || inherited
        visit(part.text ?? part[''], font)
        visit(part.extra, font)
      }
    }
    visit(component)
    return { panels: left && right, reticle: center }
  }
}

module.exports = { javaGlyphs, detector }
