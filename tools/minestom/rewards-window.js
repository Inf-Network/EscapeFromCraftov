const loot = require('./loot-window')

// These two fixtures fit on one page. CrateMenu puts the take-all control in the
// last upper slot. Vanilla may omit item_model when it matches the material.
module.exports = function rewardsWindow (page, title, packed, text) {
  if (!page || text(page.title) !== title || page.slots.length < page.inventoryStart) return false
  const cells = page.slots.slice(0, page.inventoryStart)
  const all = cells.pop()
  if (all?.name !== 'hopper' || text(all.customName) !== '全部拾取 · 仅已发现的物资') return false
  const model = all.componentMap.get('item_model')?.data
  if (packed) {
    if (model !== 'craftov:ui/info_take_all' || !loot.revealed(page)) return false
  } else if ((model ?? 'minecraft:hopper') !== 'minecraft:hopper') return false

  // Every occupied loot cell must be a revealed stack. Active clocks and hidden
  // panes retain their own material even when they have no model component.
  const stacks = cells.filter(Boolean)
  if (!stacks.length) return false
  for (const item of stacks) {
    if (item.name !== 'paper' || !/^数量 \d+\s+·\s+单价 ◈[\d,]+$/.test(text(item.customLore?.[0]))) return false
    const icon = item.componentMap.get('item_model')?.data ?? 'minecraft:paper'
    if (!icon.startsWith(packed ? 'craftov:' : 'minecraft:')) return false
  }
  return page
}
