const test = require('node:test')
const assert = require('node:assert/strict')
const vm = require('node:vm')
const fs = require('node:fs')
const path = require('node:path')
const asset = name => fs.readFileSync(path.join(__dirname, '../../main/assets/music', name), 'utf8')
const sdk = asset('sdk.js')
const ok = body => ({ statusCode: 200, body })
const http = statusCode => ({ statusCode, body: '<html>' })
const mgSong = { songId: '1140921603', copyrightId: '69058500782', contentId: '600928000000741523',
  songName: '罗生门（Follow）', duration: '214', img1: 'https://d.musicapp.migu.cn/art.jpg' }

function fixture(reply) {
  const requests = []
  const fetch = (url, options) => {
    requests.push({ url: new URL(url), options })
    return { promise: Promise.resolve().then(() => reply(new URL(url), options)) }
  }
  const ctx = vm.createContext({ URL, atob, btoa, console })
  vm.runInContext(asset('host.js'), ctx)
  // Use the real host error contract but keep every transport and dependency offline.
  Object.assign(vm.runInContext('__overrides', ctx), {
    'utils/request': { httpFetch: fetch },
    'utils/index': { formatPlayTime: String, decodeName: String, sizeFormate: String },
    'utils/musicSdk/kw/util': { formatSinger: String },
    'utils/musicSdk/utils': { toMD5: () => 'fixture', formatSingerName: () => 'artist' },
    'utils/musicSdk/wy/utils/index': { eapiRequest: () => { throw Error('wrong: legacy eapi was called') } },
    'utils/musicSdk/wy/musicDetail': {},
    'store/setting/state': { setting: {} },
  })
  vm.runInContext(sdk, ctx)
  return { requests, search: ctx.__lxSearch }
}

test('NetEase searches the HTTPS song catalog with encoded query, offset, no account cookie', async () => {
  const h = fixture(() => ok({ code: 200, result: { songs: [null, { id: 17, name: '歌曲', ar: [{ name: 'Artist' }] }], songCount: 70 } }))
  const r = await h.search('wy', '罗生门 & 稻香', 2)
  assert.equal(r.list.length, 1)
  assert.equal(r.list[0].songmid, 17)
  assert.equal(r.list[0].singer, 'Artist')
  assert.equal(r.allPage, 3)
  const [{ url, options }] = h.requests
  assert.equal(url.origin + url.pathname, 'https://music.163.com/api/cloudsearch/pc')
  assert.equal(url.searchParams.get('s'), '罗生门 & 稻香')
  assert.equal(url.searchParams.get('offset'), '30')
  assert.equal(options.accountCookie, false)
})

test('NetEase preserves failed business codes and distinguishes malformed from empty', async () => {
  const failed = fixture(() => ok({ code: 400 }))
  await assert.rejects(failed.search('wy', 'fixture', 1), e => e.musicKind === 'SEARCH_FAILED' && e.musicCode === '400')
  assert.equal(failed.requests.length, 1)
  await assert.rejects(fixture(() => ok({ code: 200, result: {} })).search('wy', 'fixture', 1), e => e.musicKind === 'PARSE')
  assert.equal((await fixture(() => ok({ code: 200, result: { songs: [], songCount: 0 } })).search('wy', 'fixture', 1)).list.length, 0)
})

test('Kuwo searches its HTTPS web endpoint, preserving IDs and accepting optional metadata', async () => {
  const h = fixture(() => ok({ TOTAL: '100', abslist: [null, { MUSICRID: 'MUSIC_12', SONGNAME: 'Song', ARTIST: 'Artist' }] }))
  const r = await h.search('kw', 'fixture', 2)
  assert.equal(r.list.length, 1)
  assert.equal(r.list[0].songmid, '12')
  assert.equal(r.allPage, 10)
  const [{ url }] = h.requests
  assert.equal(url.origin + url.pathname, 'https://www.kuwo.cn/search/searchMusicBykeyWord')
  assert.equal(url.searchParams.get('pn'), '1')
  assert.equal(url.searchParams.get('rn'), '10')
})

test('Kuwo reports an HTTP failure and never retries over cleartext', async () => {
  const h = fixture(() => http(502))
  await assert.rejects(h.search('kw', 'fixture', 1), /502/)
  assert.equal(h.requests.length, 1)
  assert.equal(h.requests[0].url.protocol, 'https:')
})

test('Migu web response maps real song fields, preserves identity, and uses 20-row paging', async () => {
  const h = fixture(() => ok(Array.from({ length: 20 }, (_, i) => ({
    ...mgSong, songId: String(1140921603 + i), copyrightId: String(69058500782 + i)
  }))))
  const r = await h.search('mg', '罗生门', 2)
  assert.equal(r.list.length, 20)
  assert.equal(r.list[0].name, mgSong.songName)
  assert.equal(r.list[0].songmid, mgSong.songId)
  assert.equal(r.list[0].copyrightId, mgSong.copyrightId)
  assert.equal(r.list[0].contentId, mgSong.contentId)
  assert.equal(r.list[0].img, mgSong.img1)
  assert.equal(r.allPage, 3)
  const [{ url, options }] = h.requests
  assert.equal(url.origin + url.pathname, 'https://app.u.nf.migu.cn/pc/resource/song/item/search/v1.0')
  assert.equal(url.searchParams.get('pageSize'), '20')
  assert.equal(url.searchParams.get('pageNo'), '2')
  assert.equal(options.accountCookie, false)
})

test('Migu falls back once to the original HTTPS endpoint on connection failure', async () => {
  const h = fixture(url => {
    if (url.hostname === 'app.u.nf.migu.cn') throw Error('TLS negotiation failed')
    return ok({ code: '000000', songResultData: { totalCount: 60, resultList: [
      { songId: '1', copyrightId: 'one', name: 'A' }, [{ songId: '2', copyrightId: 'two', name: 'B' }],
    ] } })
  })
  const r = await h.search('mg', 'fixture', 2)
  assert.equal(r.list.length, 2)
  assert.equal(r.allPage, 3)
  assert.equal(h.requests.length, 2)
  assert.equal(h.requests[1].url.origin, 'https://jadeite.migu.cn')
  assert.equal(h.requests[1].url.searchParams.get('pageSize'), '20')
  assert.equal(h.requests[1].url.searchParams.get('pageNo'), '2')
})

test('Migu does not fall back for an empty catalog page, access denial, rate limit, or cancellation', async () => {
  const h = fixture(() => ok([]))
  assert.equal((await h.search('mg', 'fixture', 1)).allPage, 1)
  assert.equal(h.requests.length, 1)
  for (const status of [401, 403, 429]) {
    const f = fixture(() => http(status))
    await assert.rejects(f.search('mg', 'fixture', 1), new RegExp(String(status)))
    assert.equal(f.requests.length, 1)
  }
  const c = fixture(() => { throw Error('请求已取消') })
  await assert.rejects(c.search('mg', 'fixture', 1), /取消/)
  assert.equal(c.requests.length, 1)
})

test('Migu keeps a real failure visible when both HTTPS endpoints fail', async () => {
  const h = fixture(url => url.hostname === 'app.u.nf.migu.cn' ? http(502) : http(503))
  await assert.rejects(h.search('mg', 'fixture', 1), /503/)
  assert.equal(h.requests.length, 2)
  assert.ok(h.requests.every(r => r.url.protocol === 'https:'))
})

test('native host omits the account cookie only when explicitly opted out', async () => {
  const seen = []
  const ctx = vm.createContext({
    URL, atob, btoa, __music_http: async (_id, _url, _method, headers) => {
      seen.push(JSON.parse(headers))
      return JSON.stringify({ status: 200, body: '{}' })
    },
  })
  vm.runInContext(asset('host.js'), ctx)
  vm.runInContext("__accountCookie='MUSIC_U=fixture';__accountPlatform='wy'", ctx)
  await vm.runInContext("__httpFetch('https://music.163.com/api/cloudsearch/pc',{accountCookie:false}).promise", ctx)
  await vm.runInContext("__httpFetch('https://music.163.com/weapi/playlist/detail').promise", ctx)
  assert.equal(seen[0].Cookie, undefined)
  assert.equal(seen[1].Cookie, 'MUSIC_U=fixture')
})
