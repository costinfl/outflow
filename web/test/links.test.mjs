import assert from 'node:assert/strict'
import { test } from 'node:test'
import { webSearchUrl } from '../src/lib/links.ts'

test('a web search carries the given words and nothing else', () => {
  const url = new URL(webSearchUrl('Alex & Decor Srl Bucuresti'))
  assert.equal(url.origin + url.pathname, 'https://www.google.com/search')
  assert.deepEqual([...url.searchParams], [['q', 'Alex & Decor Srl Bucuresti']])
  assert.equal(url.hash, '')
})
