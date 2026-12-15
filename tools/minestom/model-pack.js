// Offer a known loopback pack on the fixture's own port. No HTTP server or download is needed.
const fallback = '0123456789abcdef0123456789abcdef01234567'

module.exports = function modelPack (port, hash = fallback) {
  const url = `http://127.0.0.1:${port}/craftov.zip`
  // Leave compact panels undeclared so the existing dialog button checks still exercise vanilla actions.
  const env = { CRAFTOV_PACK_URL: url, CRAFTOV_PACK_SHA1: hash }

  function attach (bot) {
    let replied = false
    let failure
    bot._client.once('add_resource_pack', packet => {
      if (packet.url !== url || packet.hash !== hash || !packet.uuid) {
        failure = Error(`Unexpected pack for ${bot.username}: ${packet.url} ${packet.hash} ${packet.uuid}`)
        return
      }
      // Accepted, downloaded, successfully loaded. Reply to this connection's offer only.
      for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
      replied = true
    })
    // The greeting can precede the server's inventory refresh. Slot 44 is fixed even on raid reconnect.
    return () => {
      if (failure || bot.failure) throw failure || bot.failure
      return replied && bot.inventory.slots[44]?.componentMap.get('item_model')?.data === 'craftov:ui/terminal'
    }
  }

  return { env, attach, text }
}

// CargoMenu prefixes stash and trader titles with negative spacing, one backdrop and more spacing.
function text (n) {
  if (typeof n === 'string') return n
  if (!n) return ''
  if (Array.isArray(n)) return n.map(text).join('')
  if (typeof n.type === 'string' && 'value' in n) return text(n.value)
  const value = text(n.text)
  const background = n.font && /^[\uf800-\uf809]+[\ue100-\ue1ff][\uf800-\uf809]+$/.test(value)
  return (background ? '' : value) + text(n['']) + text(n.extra)
}
