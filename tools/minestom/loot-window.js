// A timed window opens before the first reveal. Inventory assertions that compare a whole
// roll must wait for the rest, and must not count the menu's own action as an item.
const model = item => item?.componentMap.get('item_model')?.data
const takeAll = 'craftov:ui/info_take_all'
const pending = new Set(['craftov:ui/search_active', 'craftov:ui/search_hidden'])
const cells = page => page.slots.slice(0, page.inventoryStart)
const revealed = page => page && cells(page).some(i => model(i) === takeAll) &&
  !cells(page).some(i => pending.has(model(i))) && page
const stacks = page => cells(page).filter(i => i && model(i) !== takeAll && !pending.has(model(i)))

module.exports = { revealed, stacks }
