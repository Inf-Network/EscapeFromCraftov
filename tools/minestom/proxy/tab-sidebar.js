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
    const scores = action === 0 ? new Set() : objectives.get(name)?.scores
    if (scores) objectives.set(name, { title: displayText?.value?.text?.value ?? displayText?.value, scores })
  })
  client.on('scoreboard_score', ({ scoreName, itemName }) => {
    objectives.get(scoreName)?.scores.add(itemName)
  })
  client.on('reset_score', ({ entity_name: itemName, objective_name: scoreName }) => {
    for (const [name, objective] of objectives) {
      if (scoreName == null || scoreName === name) objective.scores.delete(itemName)
    }
  })
  return (peer = false) => {
    const active = objectives.get(current)
    const lines = [...(active?.scores ?? [])].map(item => bot.teamMap[item]?.prefix.toString())
    if (conflict || !active || objectives.size !== 1 || active.title !== (peer ? 'Peer lobby' : 'Craftov lobby') ||
        lines.length !== 1 || lines[0] !== (peer ? 'Peer sidebar' : 'Game sidebar')) {
      return JSON.stringify({ current, conflict, objectives: [...objectives.keys()], title: active?.title, lines })
    }
  }
}

module.exports = { configure, observe }
