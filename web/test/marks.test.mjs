import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { COLORS, ICONS, marksOf, parseHidden, tintOf } from '../src/marks/styles.ts'

const api = JSON.parse(readFileSync(new URL('../../api/openapi.json', import.meta.url)))
const css = readFileSync(new URL('../src/index.css', import.meta.url), 'utf8')

test('every colour and icon the API knows can be drawn, in light and dark', () => {
  const { color, icon } = api.components.schemas.Mark.properties
  assert.deepEqual(Object.keys(COLORS).sort(), [...color.enum].sort())
  assert.deepEqual(Object.keys(ICONS).sort(), [...icon.enum].sort())
  for (const c of color.enum) {
    // :root, the chosen dark theme, and the device's dark theme
    assert.equal(css.split(`--mark-${c.toLowerCase()}:`).length - 1, 3, c)
  }
})

const recurring = { id: 1, code: 'RECURRING' }
const transfer = { id: 2, code: 'OWN_TRANSFER' }
const family = { id: 3, code: 'FAMILY' }
const marks = [recurring, transfer, family]

test('a transaction shows its mark, with recurring beside it', () => {
  const rent = { subscriptionState: 'CONFIRMED', markId: 3 }
  assert.deepEqual(marksOf(rent, marks), [recurring, family])
  assert.equal(tintOf(marksOf(rent, marks)), family)
  assert.equal(tintOf([recurring]), undefined)
  assert.deepEqual(marksOf({ subscriptionState: 'PROPOSED' }, marks), [], 'a proposal is still a guess')
  assert.deepEqual(marksOf(rent, marks, new Set([3])), [recurring])
})

test('hidden marks from storage', () => {
  assert.deepEqual(parseHidden('3,1,3,x,-2,'), [3, 1])
  assert.deepEqual(parseHidden(null), [])
})
