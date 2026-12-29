import assert from 'node:assert/strict'
import { test } from 'node:test'
import { answerOf, title, whoseOf } from '../src/lib/counterparts.ts'

test('the answer sent is the one shown', () => {
  for (const [stored, whose] of [
    [{ belongs: 'OTHER' }, 'OTHER'],
    [{ belongs: 'SAVINGS' }, 'SAVINGS'],
    [{ accountId: 2, learned: false }, 'account:2'],
    [{}, ''],
  ]) {
    assert.equal(whoseOf(stored), whose)
    const { learned, ...answer } = stored
    assert.deepEqual(answerOf('', whose), answer)
  }
  // A learned account is not something the user said: saving a name must not turn it into their answer.
  assert.equal(whoseOf({ accountId: 2, learned: true }), '')
  assert.deepEqual(answerOf('  My BCR credit ', ''), { name: 'My BCR credit' })
})

test('an account reads by its name, else by whose it is', () => {
  assert.equal(title({ name: 'My Revolut', holder: 'Ion', label: 'Revolut ···1' }), 'My Revolut')
  assert.equal(title({ holder: 'Ion', label: 'Revolut ···1' }), 'Ion')
  assert.equal(title({ label: 'Revolut ···1' }), 'Revolut ···1')
  assert.equal(title({ holder: 'Ion', label: 'ING ···1', roundUp: true }), 'ING Round Up')
})
