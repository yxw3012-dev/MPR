// SPDX-License-Identifier: AGPL-3.0-or-later
// Offline response replay for the exact bundled adapters. No credentials or network access.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'

const dir = process.env.MPR_MUSIC_ASSETS || fileURLToPath(new URL('../../main/assets/music/', import.meta.url))
const scripts = Object.fromEntries(['host', 'sdk', 'musicfree-host'].map(name =>
  [name, new vm.Script(readFileSync(join(dir, name + '.js'), 'utf8'), { filename: name + '.js' })]))

function replay(body, status = 200, plugin = false) {
  const calls = []
  const codes = []
  const stages = []
  const context = vm.createContext({
    URL, btoa, atob,
    __music_http: async (id, url, method, headers) => {
      const call = { id, url, method, headers: JSON.parse(headers) }
      calls.push(call)
      if (calls.length > 10) throw Error('excess requests')
      const response = typeof body === 'function' ? body(call) : {status, body}
      return JSON.stringify({ status: response.status, body: JSON.stringify(response.body) })
    },
    __music_status: (id, code) => codes.push([id, code]),
    __music_diagnostic: (...args) => stages.push(args),
    // The Kotlin matcher has separate tests. Supply scores to exercise the JS ranking contract.
    __music_match: (title, artist, album, seconds) => title === 'Demo' && artist === 'Band' && +seconds === 180
      ? (album === 'Original' ? 100 : 90) : 0,
    __music_abort() {}, __music_delay: async () => {},
    __crypto_utf8_to_hex: x => Buffer.from(x).toString('hex'),
    __crypto_hex_to_utf8: x => Buffer.from(x, 'hex').toString(),
    // Host implementations are deliberately stubbed. No live request is made or signed.
    __crypto_digest_hex: () => '0'.repeat(40), __crypto_get_random_values_hex: n => '00'.repeat(n),
    __music_aes: () => '', __music_rsa: () => '',
    __mfModules: { axios: { defaults: {} } },
  })
  if (plugin) delete context.__music_status
  scripts.host.runInContext(context)
  scripts[plugin ? 'musicfree-host' : 'sdk'].runInContext(context)
  return { context, calls, codes, stages }
}

// The verified P163 SDK prefers the web catalog. To exercise the old response shapes,
// deliberately fail that endpoint once, then give the original HTTPS endpoint its fixture.
const legacyMigu = (body, status = 200) => replay(({url}) =>
  new URL(url).origin === 'https://app.u.nf.migu.cn' ? { status: 502, body: {} } : { status, body })
const expectMiguFallback = calls => {
  assert.deepEqual(calls.map(({url}) => new URL(url).origin), [
    'https://app.u.nf.migu.cn', 'https://jadeite.migu.cn',
  ])
}

const song = { name: 'Demo', songId: '1', singerList: [{ name: 'Band' }], copyrightId: 'grant', duration: 180 }
for (const [shape, resultList] of [['grouped', [[song]]], ['flat', [song]], ['mixed', [null, [song], song]]]) {
  test('Migu ' + shape + ' rows preserve IDs, deduplicate and parse duration', async () => {
    const { context, calls } = legacyMigu({ code: '000000', songResultData: { totalCount: 1, resultList } })
    const { list } = await context.__lxSearch('mg', 'Demo', 1)
    expectMiguFallback(calls)
    assert.equal(list.length, 1)
    assert.equal(list[0].copyrightId, 'grant')
    assert.equal(list[0].interval, '3:00')
    assert.equal(list[0].singer, 'Band')
  })
}
test('Migu empty differs from malformed payload', async () => {
  const empty = legacyMigu({ code: '000000', songResultData: { totalCount: 0, resultList: [] } })
  assert.equal((await empty.context.__lxSearch('mg', 'Demo', 1)).list.length, 0)
  expectMiguFallback(empty.calls)
  const malformed = legacyMigu({ code: '000000', songResultData: { totalCount: 8, resultList: {} } })
  await assert.rejects(malformed.context.__lxSearch('mg', 'Demo', 1), e => e.musicKind === 'PARSE')
  expectMiguFallback(malformed.calls)
})

for (const [name, status, code] of [['502', 502, 502], ['login expired', 200, 401], ['rate limit', 429, 429]]) {
  test('QQ ' + name + ' terminates after one call', async () => {
    const { context, calls, codes } = replay({ code: 0, req: { code } }, status)
    await assert.rejects(context.__lxSearch('tx', 'Demo', 1))
    console.log('QQ', name, 'calls', calls.length)
    assert.equal(calls.length, 1)
    assert.equal(String(codes[0][1]), String(code))
  })
}
test('QQ empty and malformed list have different outcomes', async () => {
  const ok = replay({ code: 0, req: { code: 0, data: { body: { item_song: [] }, meta: { estimate_sum: 0 } } } })
  assert.equal((await ok.context.__lxSearch('tx', 'Demo', 1)).list.length, 0)
  const bad = replay({ code: 0, req: { code: 0, data: { body: {}, meta: { estimate_sum: 4 } } } })
  await assert.rejects(bad.context.__lxSearch('tx', 'Demo', 1), e => e.musicKind === 'PARSE')
})
test('NetEase granted song, quality and expiration stay together', async () => {
  const row = { id: 12, url: 'https://fixture.126.net/song', level: 'standard', expi: 123 }
  const { context, calls } = replay({ code: 200, data: [row] })
  context.__accountCookie = 'fixture=only'
  const granted = await context.__lxAccountUrl({ songmid: '12' }, '320k')
  assert.equal(granted.url, row.url)
  assert.equal(granted.level, 'standard')
  assert.equal(calls.length, 1)
  assert.equal(granted.expi, 123)
})
for (const [reason, fields] of [
  ['MATCH_REJECTED', { id: 42 }], ['PREVIEW', { freeTrialInfo: { start: 0, end: 15 } }],
  ['PREVIEW', { isTrial: '1' }], ['PERMISSION', { is_drm: true }],
  ['PERMISSION', { fee: 1, url: null }], ['NOT_FOUND', { url: null }],
]) {
  test('NetEase refuses ' + reason + ' (' + Object.keys(fields).join(',') + ') without retry or substituted track', async () => {
    const { context, calls } = replay({ code: 200, data: [{ id: 12, url: 'https://fixture.126.net/song', ...fields }] })
    await assert.rejects(context.__lxAccountUrl({ songmid: '12', noCopyrightRcmd: { songId: 98 } }, '320k'),
      e => e.musicKind === reason)
    assert.equal(calls.length, 1)
  })
}
test('built-in account credentials stay on HTTPS and only on the issuing service', async () => {
  const { context, calls } = replay({})
  context.__accountCookie = 'fixture=only'
  context.__accountPlatform = 'wy'
  for (const url of ['https://music.163.com/song', 'https://music.163.com.other.invalid/song', 'http://music.163.com/song']) {
    await vm.runInContext('(__httpFetch(' + JSON.stringify(url) + ').promise)', context)
  }
  assert.deepEqual(calls.map(call => call.headers.Cookie), ['fixture=only', undefined, undefined])
})
test('MusicFree chooses best album, preserves opaque IDs and only calls getMediaSource once', async () => {
  const { context, stages } = replay(null, 200, true)
  const row = { title: 'Demo', artist: 'Band', duration: 180 }
  const selected = []
  context.__loadMusicSource(module => {
    module.exports = {
      platform: 'Example',
      search: async () => ({ data: [{ ...row, custom: 4 }, { ...row, album: 'Original', custom: 7 }] }),
      getMediaSource: async item => { selected.push(item.custom); return { url: 'https://example.invalid/audio' } },
    }
  })
  await context.__resolveMusic('mg', { __msMusicItem: { ...row, album: 'Original' } }, '320k')
  assert.deepEqual(selected, [7])
  assert.ok(stages.length >= 2)
})
test('MusicFree distinguishes no rows, malformed rows, mismatches and trial URLs', async () => {
  const row = { title: 'Demo', artist: 'Band', duration: 180 }
  for (const [reason, data] of [['SEARCH_EMPTY', []], ['PARSE', null], ['MATCH_REJECTED', [{ ...row, title: 'Wrong' }]], ['PREVIEW', [row]]]) {
    const { context } = replay(null, 200, true)
    context.__loadMusicSource(module => {
      module.exports = { platform: 'Example', search: async () => ({ data }),
        getMediaSource: async () => ({ url: 'https://example.invalid/audio', freeTrialInfo: {} }) }
    })
    await assert.rejects(context.__resolveMusic('mg', { __msMusicItem: row }, '320k'), e => e.musicKind === reason)
  }
})

test('explicit cookies cannot survive an insecure or mismatched account request', async () => {
  const { context, calls } = replay({})
  context.__accountCookie = 'fixture=only'
  context.__accountPlatform = 'wy'
  for (const url of ['https://music.163.com/', 'https://music.163.com.example.com/', 'http://music.163.com/',
    'https://music.163.com:8080/', 'https://music.163.com@evil.example/']) {
    await vm.runInContext('(__httpFetch(' + JSON.stringify(url) + ',{headers:{cookie:"fixture=only"}}).promise)', context)
  }
  assert.deepEqual(calls.map(c => c.headers.Cookie || c.headers.cookie), ['fixture=only', undefined, undefined, undefined, undefined])
})

test('MusicFree rejects numeric preview and protected streams while allowing explicit false flags', async () => {
  for (const [grant, error] of [[{is_preview:1},'PREVIEW'],[{drm:{type:'unknown'}},'PERMISSION'],[{isDrm:'0', isTrial:false}, null]]) {
    const { context } = replay(null, 200, true)
    context.__loadMusicSource(module => {
      module.exports = { platform:'咪咕', getMediaSource: async () => ({url:'https://example.invalid/audio', ...grant}) }
    })
    const result = context.__resolveMusic('mg', {__msMusicItem:{title:'Demo', artist:'Band'}}, '320k')
    if (error) await assert.rejects(result, e => e.musicKind === error)
    else assert.equal((await result).url,'https://example.invalid/audio')
  }
})

const searchBodies = {
  kw: rows => ({ TOTAL: String(rows.length), SHOW: '1', abslist: rows }),
  kg: rows => ({ error_code: 0, data: { total: rows.length, lists: rows } }),
  wy: rows => ({ code: 200, data: { totalCount: rows.length, resources: rows } }),
  mg: rows => ({ code: '000000', songResultData: { totalCount: rows.length, resultList: rows } }),
  tx: rows => ({ code: 0, req: { code: 0, data: { body: { item_song: rows }, meta: { estimate_sum: rows.length } } } }),
}
const validRows = {
  kw: { MUSICRID: 'MUSIC_11', SONGNAME: 'Demo', ARTIST: 'Band', DURATION: '180' },
  kg: { Audioid: 11, FileHash: 'demoHash', Singers: [{ name: 'Band' }], SongName: 'Demo', Duration: 180 },
  wy: { baseInfo: { simpleSongData: { id: 11, name: 'Demo', ar: [{ name: 'Band' }], dt: 180000 } } },
  mg: song,
  tx: { mid: 'id', title: 'Demo', id: 11, singer: [{ name: 'Band' }], interval: 180, file: { media_mid: 'id', size_320mp3: 12345 } },
}
for (const [platform, body] of Object.entries(searchBodies)) {
  const fixture = platform === 'mg' ? legacyMigu : replay
  const assertAttempts = platform === 'mg' ? expectMiguFallback : calls => assert.equal(calls.length, 1)
  test(platform + ' search cannot accept a success-shaped error response', async () => {
    const { context, calls } = fixture(body([]), 502)
    await assert.rejects(context.__lxSearch(platform, 'Demo', 1))
    assertAttempts(calls)
  })
  test(platform + ' search distinguishes no matches, invalid rows and partial results', async () => {
    const none = fixture(body([]))
    assert.equal((await none.context.__lxSearch(platform, 'Demo', 1)).list.length, 0)
    assertAttempts(none.calls)
    const invalid = fixture(body([null, {}]))
    await assert.rejects(invalid.context.__lxSearch(platform, 'Demo', 1), e => e.musicKind === 'PARSE')
    assertAttempts(invalid.calls)
    const fixtures = body([null, validRows[platform], {}])
    const mixed = platform === 'kg' ? replay(({url}) =>
      new URL(url).hostname === 'gateway.kugou.com'
        ? {status: 502, body: {}} // optional quality metadata must not drop the catalog row
        : {status: 200, body: fixtures}) : fixture(fixtures)
    const { list } = await mixed.context.__lxSearch(platform, 'Demo', 1)
    if (platform === 'kg') {
      assert.deepEqual(mixed.calls.map(({url}) => new URL(url).origin), [
        'https://songsearch.kugou.com', 'https://gateway.kugou.com',
      ])
    } else assertAttempts(mixed.calls)
    assert.equal(list.length, 1)
    assert.equal(list[0].name, 'Demo')
    assert.equal(list[0].singer, 'Band')
    assert.equal(list[0].interval, '3:00')
    if (platform === 'tx') assert.deepEqual(Array.from(list[0].types, x => x.type), ['320k'])
    if (platform === 'kw') {
      const endpoint = new URL(mixed.calls[0].url)
      assert.equal(endpoint.protocol, 'https:')
      assert.equal(endpoint.searchParams.has('uid'), false)
    }
  })
}

test('imported modules retain status handling and cannot report account business codes', async () => {
  const { context, calls, codes } = replay({ code: 301 }, 502, true)
  const reply = await vm.runInContext('__httpFetch("https://example.invalid/item").promise', context)
  assert.equal(reply.statusCode, 502)
  assert.equal(reply.body.code, 301)
  assert.equal(calls.length, 1)
  assert.equal(codes.length, 0)
})

test('NetEase accepts canonical string codes but rejects zero TTL and ambiguous rows', async () => {
  const row = {id: 12, code: '200', url:'https://fixture.126.net/song', expi: 123}
  const resolve = data => replay({code:'200', data}).context.__lxAccountUrl({songmid:'12'}, '320k')
  assert.equal((await resolve([row])).url, row.url)
  await assert.rejects(resolve([{...row, expi:0}]))
  await assert.rejects(resolve([row, {...row, id:13}]))
})
test('MusicFree lyrics-only search is never advertised for playback', () => {
  const {context} = replay(null, 200, true)
  assert.throws(() => context.__loadMusicSource(module => {
    module.exports = {platform:'Fixture', supportedSearchType:['lyric'], search:async () => []}
  }))
})
test('MusicFree keeps plugin identity, actual quality and no-store', async () => {
  const {context} = replay(null, 200, true)
  const target = {title:'Demo', artist:'Band', duration:180, id:'catalog'}
  context.__loadMusicSource(module => {
    module.exports = {default:{platform:'Fixture', supportedSearchType:['music'],
      search:async () => [{...target, id:'plugin'}],
      getMediaSource:async item => {
        assert.equal(item.id, 'plugin')
        return {url:'https://fixture.invalid/audio', quality:'low', maxAge:0}
      }}}
  })
  const result = await context.__resolveMusic('tx', {__msMusicItem:target}, '320k')
  assert.equal(result.quality, '128k')
  assert.equal(result.noStore, true)
})
test('unsupported LX binary and multipart requests never send empty bodies', () => {
  const {context, calls} = replay(null, 200, true)
  for (const options of [{binary:true}, {formData:{test:'1'}}])
    assert.throws(() => context.__httpFetch('https://fixture.invalid', options))
  assert.equal(calls.length, 0)
})
test('MusicFree refuses tied identities before requesting media', async () => {
  const {context} = replay(null, 200, true)
  let calls = 0
  const target = {title:'Demo', artist:'Band', duration:180}
  context.__loadMusicSource(module => {
    module.exports = {platform:'Example', search:async () => ['one','two'].map(id => ({...target,id})),
      getMediaSource:async () => { calls++; return {url:'https://fixture.invalid/audio'} }}
  })
  await assert.rejects(context.__resolveMusic('wy',{__msMusicItem:target},'320k'), e => e.musicKind === 'MATCH_REJECTED')
  assert.equal(calls,0)
})
test('MusicFree search alone cannot claim media capability', () => {
  const {context} = replay(null, 200, true)
  assert.throws(() => context.__loadMusicSource(module => {
    module.exports = {platform:'Example',search:async () => []}
  }),/仅能搜索/)
})

for (const [scope, code, subCode] of [['envelope', 2001, 0], ['submodule', 0, 2001]]) {
  test('QQ HTTP 200 business 2001 at ' + scope + ' is a typed search failure without retry', async () => {
    const { context, calls, codes } = replay({ code, req: { code: subCode } }, 200)
    await assert.rejects(context.__lxSearch('tx', 'Demo', 1),
      error => error.musicKind === 'SEARCH_FAILED' && error.musicCode === '2001')
    assert.equal(calls.length, 1)
    assert.deepEqual(codes.map(([, value]) => String(value)), ['2001'])
  })
}
