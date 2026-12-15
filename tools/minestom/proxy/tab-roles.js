// Synthetic labels separate team formatting from the backend's own nicknames.
const assert = require('node:assert/strict')
const groups = `_DEFAULT_:
  tabprefix: '[List] '
  tagprefix: '[Team] '
  customtabname: '%player%'
  tabsuffix: ''
  tagsuffix: ''
`
function configure (source, gameLabels) {
  for (const [section, block] of Object.entries({
    'tablist-name-formatting': gameLabels ? `  enabled: true
  disable-condition: '%server%=craftov-test'` : '  enabled: true',
    'scoreboard-teams': `  enabled: true
  enable-collision: true
  invisible-nametags: false
  sorting-types:
    - 'PLACEHOLDER:%server%:craftov-test,social-peer'
    - 'PLACEHOLDER:%group%:default'
    - 'GROUPS:default'
    - 'PLACEHOLDER_A_TO_Z:%player%'
  case-sensitive-sorting: true
  can-see-friendly-invisibles: false`,
    'proxy-support': `  enabled: true
  type: PLUGIN
  channel-name-suffix: local-test
  plugin:
    name: RedisBungee`
  })) {
    const pattern = new RegExp(`^${section}:\\n[\\s\\S]*?(?=^\\S)`, 'm')
    assert(pattern.test(source), `Missing TAB section ${section}`)
    source = source.replace(pattern, `${section}:\n${block}\n\n`)
  }
  return source
}
function mismatch (viewer, allowed, gameLabels = false) {
  for (const player of allowed) {
    const name = player.username
    const rendered = viewer.players[name]?.displayName?.toString()
    const prefix = viewer.teamMap[name]?.prefix.toString()
    const expected = gameLabels ? '[Local] ' + player.label : '[List] ' + name
    if (prefix !== '[Team] ' || rendered !== expected) {
      return `TAB role mismatch: ${viewer.username} -> ${name}, tag=${JSON.stringify(prefix)}, list=${JSON.stringify(rendered)}`
    }
  }
}
module.exports = { groups, configure, mismatch }
