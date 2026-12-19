// SPDX-License-Identifier: AGPL-3.0-or-later
// Offline playback of NetEase and QQ responses against the shipped SDK and host.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'

const dir = process.env.MPR_MUSIC_ASSETS || fileURLToPath(new URL('../../main/assets/music/', import.meta.url))
const scripts = ['host', 'sdk'].map(name =>
  new vm.Script(readFileSync(join(dir, name + '.js'), 'utf8'), { filename: name + '.js' }))

function replay(platform, body) {
  const calls = []
  const context = vm.createContext({
    URL, btoa, atob,
    __accountCookie: 'fixture=never-forward-to-lyrics',
    __accountPlatform: platform,
    __music_http: async (id, rawUrl, method, rawHeaders) => {
      calls.push({ url: new URL(rawUrl), method, headers: JSON.parse(rawHeaders) })
      return JSON.stringify({ status: 200, body: typeof body === 'string' ? body : JSON.stringify(body) })
    },
    __music_status() {}, __music_diagnostic() {}, __music_abort() {}, __music_delay: async () => {},
    __crypto_utf8_to_hex: x => Buffer.from(x).toString('hex'),
    __crypto_hex_to_utf8: x => Buffer.from(x, 'hex').toString(),
    __crypto_digest_hex: () => '0'.repeat(40), __crypto_get_random_values_hex: n => '00'.repeat(n),
    __music_aes: () => '', __music_rsa: () => '',
  })
  for (const script of scripts) script.runInContext(context)
  return { calls, lyric: id => context.__lxLyric(platform, { songmid: id }) }
}

const text = '[00:01.20]合成歌词'
const assertNoAccountCookie = headers => {
  assert.equal(Object.keys(headers).some(key => key.toLowerCase() === 'cookie'), false)
}

test('NetEase lyrics fetch by exact catalog ID with no account cookie', async () => {
  const h = replay('wy', { code: 200, lrc: { lyric: text } })
  assert.equal((await h.lyric('85571')).lyric, text)
  assert.equal(h.calls.length, 1)
  const [{ url, headers }] = h.calls
  assert.equal(url.origin + url.pathname, 'https://music.163.com/api/song/lyric')
  assert.equal(url.searchParams.get('id'), '85571')
  assertNoAccountCookie(headers)
})

test('QQ lyrics keep the native MID and decode both JSON and JSONP without credentials', async () => {
  const payload = { code: 0, lyric: Buffer.from(text).toString('base64'), trans: Buffer.from('[00:01.20]translation').toString('base64') }
  for (const body of [payload, 'callback(' + JSON.stringify(payload) + ');']) {
    const h = replay('tx', body)
    const result = await h.lyric('001FixtureQqMid')
    assert.equal(result.lyric, text)
    assert.equal(result.tlyric, '[00:01.20]translation')
    assert.equal(h.calls.length, 1)
    const [{ url, headers }] = h.calls
    assert.equal(url.origin + url.pathname, 'https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg')
    assert.equal(url.searchParams.get('songmid'), '001FixtureQqMid')
    assertNoAccountCookie(headers)
  }
})

test('invalid IDs and empty provider results never turn into unrelated lyrics', async () => {
  for (const [platform, badId, goodId, badBody] of [
    ['wy', 'A127&x=1', '85571', { code: 404 }],
    ['tx', '??', '001FixtureQqMid', { code: 1000, lyric: Buffer.from(text).toString('base64') }],
  ]) {
    const h = replay(platform, badBody)
    assert.equal((await h.lyric(badId)).lyric, '')
    assert.equal(h.calls.length, 0)
    assert.equal((await h.lyric(goodId)).lyric, '')
    assert.equal(h.calls.length, 1)
  }
})
