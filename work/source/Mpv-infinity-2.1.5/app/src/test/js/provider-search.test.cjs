const test = require('node:test')
const assert = require('node:assert/strict')
const vm = require('node:vm')
const fs = require('node:fs')
const sdk = fs.readFileSync(require('node:path').join(__dirname, '../../main/assets/music/sdk.js'), 'utf8')

function sdkWith(reply) {
  const requests = []
  const fetch = (url) => {
    requests.push(url)
    return { promise: Promise.resolve().then(() => reply(url)) }
  }
  const ctx = vm.createContext({
    __overrides: {
      'utils/request': { httpFetch: fetch },
      'utils/index': { formatPlayTime: String, decodeName: String, sizeFormate: String },
      'utils/musicSdk/kw/util': { formatSinger: String },
      'utils/musicSdk/utils': { toMD5: () => 'fixture', formatSingerName: () => 'artist' },
      'utils/musicSdk/wy/utils/index': { eapiRequest: fetch },
      'utils/musicSdk/wy/musicDetail': {},
      'store/setting/state': { setting: {} },
    },
    console,
  })
  vm.runInContext(sdk, ctx)
  return { requests, search: ctx.__lxSearch }
}
const ok = (body) => ({ statusCode: 200, body })

test('NetEase keeps valid songs in a mixed batch and rejects non-song resources', async () => {
  const song = { id: 17, name: 'Example', ar: [{ name: 'Artist' }] }
  const data = { code: 200, data: { totalCount: 2, resources: [{ id: 44, name: 'Playlist' }, { baseInfo: { simpleSongData: song } }] } }
  const h = sdkWith(() => ok({ '/api/search/song/list/page': data }))
  const r = await h.search('wy', 'fixture', 1)
  assert.equal(r.list.length, 1)
  assert.equal(r.list[0].songmid, 17)
  assert.equal(r.list[0].albumName, '')
  assert.equal(h.requests.length, 1)
})
test('NetEase accepts a song-only response and preserves the provider failure code', async () => {
  const h = sdkWith(() => ok({ code: 200, result: { songs: [{ id: 3, name: 'Song' }], songCount: 1 } }))
  assert.equal((await h.search('wy', 'fixture', 1)).list.length, 1)
  const f = sdkWith(() => ok({ code: 503 }))
  await assert.rejects(f.search('wy', 'fixture', 1), /503/)
  assert.equal(f.requests.length, 1)
})
test('NetEase does not mistake an unknown envelope for an empty result', async () => {
  const h = sdkWith(() => ok({ code: 200, data: { totalCount: null } }))
  await assert.rejects(h.search('wy', 'fixture', 1), /无法识别/)
})
test('Kuwo keeps search results with no optional quality metadata', async () => {
  const h = sdkWith(() => ok({ TOTAL: '3', abslist: [{ bad: true }, { MUSICRID: 'MUSIC_12', SONGNAME: 'Song', ARTIST: 'Artist' }] }))
  const r = await h.search('kw', 'fixture', 1)
  assert.equal(r.list.length, 1)
  assert.equal(r.list[0].songmid, '12')
  assert.equal(h.requests.length, 1)
})
test('Kuwo reports an actual HTTP failure instead of caching an empty result', async () => {
  const h = sdkWith(() => ({ statusCode: 502, body: '<html>' }))
  await assert.rejects(h.search('kw', 'fixture', 1), /502/)
  assert.equal(h.requests.length, 1)
})
test('Migu reads nested and flat rows without changing the HTTPS endpoint', async () => {
  const h = sdkWith(() => ok({ code: 0, songResultData: { totalCount: 2, resultList: [
    { songId: '1', copyrightId: 'one', name: 'A' }, [{ songId: '2', copyrightId: 'two', name: 'B' }],
  ] } }))
  assert.equal((await h.search('mg', 'fixture', 1)).list.length, 2)
  assert.match(h.requests[0], /^https:\/\/jadeite\.migu\.cn\//)
})
test('Migu preserves a TLS error and does not fall back to HTTP', async () => {
  const h = sdkWith(() => { throw Error('TLS certificate rejected') })
  await assert.rejects(h.search('mg', 'fixture', 1), /TLS certificate rejected/)
  assert.equal(h.requests.length, 1)
})
