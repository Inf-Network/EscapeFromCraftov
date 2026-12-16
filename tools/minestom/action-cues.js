// Observe only the two private marker colours and their matching sound events on this connection.
module.exports = function watchCues (bot) {
  const counts = { primary: 0, hit: 0, focus: 0, restored: 0, gold: 0, cyan: 0 }
  const vanilla = new Map(Object.entries({
    'entity.firework_rocket.blast': 'primary',
    'entity.experience_orb.pickup': 'hit',
    'block.lever.click': 'focus',
    'block.note_block.chime': 'restored'
  }).map(([name, cue]) => [bot.registry.soundsByName[name].id - 1, cue]))
  const packed = { 'craftov:hit.body': 'hit', 'craftov:gun.ads': 'focus', 'craftov:gun.reload_done': 'restored' }
  const totals = { custom: 0, vanilla: 0 }
  bot._client.on('sound_effect', p => {
    // Other channels also use chimes, e.g. the landing announcement.
    if (p.soundCategory !== 'player') return
    const key = p.sound.data?.soundName
    const cue = key ? (/^craftov:gun\.[a-z0-9_]+\.fp(?:_s)?$/.test(key) ? 'primary' : packed[key]) : vanilla.get(p.sound.soundId)
    if (!cue) return
    counts[cue]++
    totals[key ? 'custom' : 'vanilla']++
  })
  bot._client.on('world_particles', p => {
    if (p.particle.type !== 'dust') return
    const rgb = p.particle.data.color & 0xffffff
    if (rgb === 0xF2B544) counts.gold += p.amount
    if (rgb === 0x57F5EB) counts.cyan += p.amount
  })
  return () => ({ ...counts, ...totals })
}
