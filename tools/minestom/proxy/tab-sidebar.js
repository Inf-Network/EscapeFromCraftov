// A fresh scoreboard per backend makes stale content observable after transfers.
const assert = require('node:assert/strict')

function configure (defaults) {
  const config = defaults.replace(/^scoreboard:\n[\s\S]*?(?=^\S)/m, `scoreboard:
  enabled: true
  toggle-command: /sb
  remember-toggle-choice: false
  hidden-by-default: false
  delay-on-join-milliseconds: 0
  scoreboards:
    game:
      display-condition: "%server%=craftov-test"
      title: 'Craftov lobby'
      lines: ['Game sidebar']
    peer:
      title: 'Peer lobby'
      lines: ['Peer sidebar']

`)
  assert.notEqual(config, defaults, 'Missing TAB scoreboard defaults')
  return config
}

// TAB uses invisible score holders. The visible text comes from their team prefixes.
function observe (bot) {
  const client = bot._client
  let current
  const objectives = new Map()
  let conflict = false
  client.on('scoreboard_display_objective', ({ position, name }) => {
    if (position === 1) current = name
  })
  client.on('scoreboard_objective', ({ name, action, displayText }) => {
    if (action === 1) {
      objectives.delete(name)
      if (current === name) current = undefined
      return
    }
    if (name === 'craftov_status') conflict = true
    const scores = action === 0 ? new Map() : objectives.get(name)?.scores
    if (scores) objectives.set(name, { title: displayText?.value?.text?.value ?? displayText?.value, scores })
  })
  client.on('scoreboard_score', ({ scoreName, itemName, display_name: display }) => {
    objectives.get(scoreName)?.scores.set(itemName, display)
  })
  client.on('reset_score', ({ entity_name: itemName, objective_name: scoreName }) => {
    for (const [name, objective] of objectives) {
      if (scoreName == null || scoreName === name) objective.scores.delete(itemName)
    }
  })
  return (peer = false) => {
    const active = objectives.get(current)
    const lines = [...(active?.scores ?? [])].map(([item, display]) => {
      const team = bot.teamMap[item]
      if (display != null || !team || team.suffix.toString() !== '' || item.replace(/§[0-9a-fr]/gi, '') !== '') return null
      return team.prefix.toString()
    })
    if (conflict || !active || objectives.size !== 1 || active.title !== (peer ? 'Peer lobby' : 'Craftov lobby') ||
        lines.length !== 1 || lines[0] !== (peer ? 'Peer sidebar' : 'Game sidebar')) {
      return JSON.stringify({ current, conflict, objectives: [...objectives.keys()], title: active?.title, lines })
    }
  }
}

function unexpected (viewer, allowed) {
  const visible = Object.values(viewer.players).filter(p => p.listed).map(p => p.username).sort()
  const expected = allowed.map(p => p.username).sort()
  if (visible.length !== expected.length || visible.some((name, index) => expected[index] !== name)) {
    return `${viewer.username} sees ${visible.join(',')}, expected ${expected.join(',')}`
  }
}

module.exports = { configure, observe, unexpected }
