// node --test tools/minestom/rewards-window-test.js
const assert = require('node:assert/strict')
const test = require('node:test')
const loot = require('./loot-window')
const rewardsWindow = require('./rewards-window')
const { text } = require('./model-pack')(26930)
const title = '杂物箱'

function item (name, icon, label) {
  const componentMap = new Map()
  if (icon) componentMap.set('item_model', { data: icon })
  return { name, componentMap, customName: { text: label } }
}

function stack (icon) {
  return { ...item('paper', icon, '一号电池'), customLore: [{ text: '数量 1  ·  单价 ◈380' }] }
}

const all = icon => item('hopper', icon, '全部拾取 · 仅已发现的物资')
const windowOf = (drop, action) => {
  const slots = Array(45).fill(null)
  slots[0] = drop
  slots[8] = action
  return { title: { text: title }, slots, inventoryStart: 9 }
}

for (const packed of [false, true]) {
  const mode = packed ? 'packed' : 'vanilla'
  const ready = page => rewardsWindow(page, title, packed, text)
  const drop = stack(packed ? 'craftov:battery' : 'minecraft:copper_ingot')
  const action = all(packed ? 'craftov:ui/info_take_all' : undefined)

  test(`${mode} waits for the last reveal in the current upper inventory`, () => {
    assert.equal(ready(null), false)
    const page = windowOf(drop, action)
    const active = item('clock', packed ? 'craftov:ui/search_active' : undefined, '搜索中…保持窗口打开')
    const hidden = item('gray_stained_glass_pane', packed ? 'craftov:ui/search_hidden' : undefined, '未搜索')
    page.slots[1] = active
    page.slots[2] = hidden
    assert.equal(ready(page), false)
    page.slots[1] = drop
    assert.equal(ready(page), false)
    page.slots[2] = active
    assert.equal(ready(page), false)
    page.slots[2] = drop
    page.slots[9] = active
    assert.equal(ready(page), page)
  })

  test(`${mode} rejects empty, unrelated or incomplete windows`, () => {
    assert.equal(ready(windowOf(null, action)), false)
    assert.equal(ready(windowOf(item('paper', null, '未知'), action)), false)
    const page = windowOf(drop, action)
    assert.equal(ready({ ...page, title: '仓库' }), false)
    assert.equal(ready({ ...page, inventoryStart: 54 }), false)
    assert.equal(ready(windowOf(drop, { ...action, customName: '其他操作' })), false)
    page.slots[9] = action
    page.slots[8] = null
    assert.equal(ready(page), false)
    page.slots[6] = action
    assert.equal(ready(page), false)
  })
}

test('explicit and implicit vanilla models are isolated from packed assertions', () => {
  const plain = windowOf(stack(), all('minecraft:hopper'))
  assert.equal(rewardsWindow(plain, title, false, text), plain)
  assert.equal(rewardsWindow(plain, title, true, text), false)
  assert.ok(!loot.revealed(plain))
  const packed = windowOf(stack('craftov:battery'), all('craftov:ui/info_take_all'))
  assert.equal(loot.revealed(packed), packed)
  assert.deepEqual(loot.stacks(packed), [packed.slots[0]])
  assert.equal(rewardsWindow(packed, title, false, text), false)
  packed.slots[0] = plain.slots[0]
  assert.equal(rewardsWindow(packed, title, true, text), false)
  assert.equal(rewardsWindow(windowOf(stack('craftov:battery'), all()), title, false, text), false)
})
