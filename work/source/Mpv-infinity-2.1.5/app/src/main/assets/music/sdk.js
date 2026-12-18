// Extracted from LX-X Music, Apache-2.0. See music/NOTICE.txt.
const __modules={
"utils/musicSdk/kw/musicSearch":function(module,exports){
// import '../../polyfill/array.find'

const { httpFetch }=__require("utils/request");
const { formatPlayTime, decodeName }=__require("utils/index");
// import { debug } from '../../utils/env'
const { formatSinger }=__require("utils/musicSdk/kw/util");

module.exports.default = {
  regExps: {
    mInfo: /level:(\w+),bitrate:(\d+),format:(\w+),size:([\w.]+)/,
  },
  limit: 30,
  total: 0,
  page: 0,
  allPage: 1,
  // cancelFn: null,
  musicSearch(str, page, limit) {
    const musicSearchRequestObj = httpFetch(
      `https://www.kuwo.cn/search/searchMusicBykeyWord?client=kt&all=${encodeURIComponent(str)}&pn=${page - 1}&rn=${limit}&vipver=1&show_copyright_off=1&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&mobi=1&issubtitle=1`,
      { accountCookie: false }
    )
    return musicSearchRequestObj.promise
  },
  // getImg(songId) {
  //   return httpGet(`http://player.kuwo.cn/webmusic/sj/dtflagdate?flag=6&rid=MUSIC_${songId}`)
  // },
  // getLrc(songId) {
  //   return httpGet(`http://mobile.kuwo.cn/mpage/html5/songinfoandlrc?mid=${songId}&flag=0`)
  // },
  handleResult(rawData) {
    const result = []
    if (!Array.isArray(rawData)) return result
    // console.log(rawData)
    for (let i = 0; i < rawData.length; i++) {
      const info = rawData[i]
      const songId = String(info?.MUSICRID ?? '').replace(/^MUSIC_/, '')
      if (!songId || !info.SONGNAME) continue

      const types = []
      const _types = {}

      const qualityInfo = info.N_MINFO ?? info.MINFO
      const infoArr = typeof qualityInfo === 'string' ? qualityInfo.split(';') : []
      for (let info of infoArr) {
        info = info.match(this.regExps.mInfo)
        if (info) {
          const size = info[4] ? info[4].toLocaleUpperCase() : null // <-- 核心修改在这里
          switch (info[2]) {
            case '20900':
              types.push({ type: 'master', size })
              _types.master = { size }
              break
            case '20501':
              types.push({ type: 'atmos_plus', size })
              _types.atmos_plus = { size }
              break
            case '20201':
              types.push({ type: 'atmos', size })
              _types.atmos = { size }
              break
            case '4000':
              types.push({ type: 'hires', size })
              _types.hires = { size }
              break
            case '2000':
              types.push({ type: 'flac', size })
              _types.flac = { size }
              break
            case '320':
              types.push({ type: '320k', size })
              _types['320k'] = { size }
              break
            case '128':
              types.push({ type: '128k', size })
              _types['128k'] = { size }
              break
          }
        }
      }
      types.reverse()

      let interval = parseInt(info.DURATION)

      result.push({
        name: decodeName(info.SONGNAME),
        singer: formatSinger(decodeName(info.ARTIST)),
        source: 'kw',
        // img = (info.album.name === '' || info.album.name === '空')
        //   ? `http://player.kuwo.cn/webmusic/sj/dtflagdate?flag=6&rid=MUSIC_160911.jpg`
        //   : `https://y.gtimg.cn/music/photo_new/T002R500x500M000${info.album.mid}.jpg`
        songmid: songId,
        albumId: decodeName(info.ALBUMID || ''),
        interval: Number.isNaN(interval) ? 0 : formatPlayTime(interval),
        albumName: info.ALBUM ? decodeName(info.ALBUM) : '',
        lrc: null,
        img: info.web_albumpic_short ? 'https://img1.kuwo.cn/star/albumcover/' + info.web_albumpic_short.replace('120/', '500/') : null,
        otherSource: null,
        types,
        _types,
        typeUrl: {},
      })
    }
    // console.log(result)
    return result
  },
  async search(str, page = 1, limit = this.limit) {
    // Keep requests small: larger pages from the web server can stall during body transfer.
    limit = Math.min(10, Math.max(1, Number(limit) || 10))
    const { body: result, statusCode } = await this.musicSearch(str, page, limit)
    if (statusCode !== 200) throw new Error('酷我搜索请求失败（HTTP ' + statusCode + '）')
    if (!result || (!Array.isArray(result.abslist) && String(result.TOTAL) !== '0'))
      throw new Error('酷我搜索返回了无法识别的数据')
    const list = this.handleResult(result.abslist)
    const total = Math.max(Number(result.TOTAL) || 0, (page - 1) * limit + list.length)
    return { list, allPage: Math.ceil(total / limit), total, limit, source: 'kw' }
  },
}


},
"utils/musicSdk/kw/util":function(module,exports){
// import BackgroundTimer from 'react-native-background-timer'
// import { httpGet, httpFetch } from '../../request'
const { toMD5 }=__require("utils/musicSdk/utils");
const { aesEncryptSync, aesDecryptSync, AES_MODE }=__require("utils/nativeModules/crypto");


// const kw_token = {
//   token: null,
//   isGetingToken: false,
// }

// const translationMap = {
//   "{'": '{"',
//   "'}\n": '"}',
//   "'}": '"}',
//   "':'": '":"',
//   "','": '","',
//   "':{'": '":{"',
//   "':['": '":["',
//   "'}],'": '"}],"',
//   "':[{'": '":[{"',
//   "'},'": '"},"',
//   "'},{'": '"},{"',
//   "':[],'": '":[],"',
//   "':{},'": '":{},"',
//   "'}]}": '"}]}',
// }

// export const objStr2JSON = str => {
//   return JSON.parse(str.replace(/(^{'|'}\n$|'}$|':'|','|':\[{'|'}\],'|':{'|'},'|'},{'|':\['|':\[\],'|':{},'|'}]})/g, s => translationMap[s]))
// }

const objStr2JSON = (str) => {
  return JSON.parse(
    str.replace(/('(?=(,\s*')))|('(?=:))|((?<=([:,]\s*))')|((?<={)')|('(?=}))/g, '"')
  )
}

const formatSinger = (rawData) => rawData.replace(/&/g, '、')

const matchToken = (headers) => {
  try {
    return headers['set-cookie'].match(/kw_token=(\w+)/)[1]
  } catch (err) {
    return null
  }
}

// const wait = time => new Promise(resolve => setTimeout(() => resolve(), time))

// export const getToken = (retryNum = 0) => new Promise((resolve, reject) => {
//   if (retryNum > 2) return Promise.reject(new Error('try max num'))

//   if (kw_token.isGetingToken) return wait(1000).then(() => getToken(retryNum).then(token => resolve(token)))
//   if (kw_token.token) return resolve(kw_token.token)
//   kw_token.isGetingToken = true
//   httpGet('http://www.kuwo.cn/', (err, resp) => {
//     kw_token.isGetingToken = false
//     if (err) return getToken(++retryNum)
//     if (resp.statusCode != 200) return reject(new Error('获取失败'))
//     const token = kw_token.token = matchToken(resp.headers)
//     resolve(token)
//   })
// })

// export const tokenRequest = async(url, options = {}) => {
//   let token = kw_token.token
//   if (!token) token = await getToken()
//   if (!options.headers) {
//     options.headers = {
//       Referer: 'http://www.kuwo.cn/',
//       csrf: token,
//       cookie: 'kw_token=' + token,
//     }
//   }
//   const requestObj = httpFetch(url, options)
//   requestObj.promise = requestObj.promise.then(resp => {
//     // console.log(resp)
//     if (resp.statusCode == 200) {
//       kw_token.token = matchToken(resp.headers)
//     }
//     return resp
//   })
//   return requestObj
// }

const lrcTools = {
  rxps: {
    wordLine: /^(\[\d{1,2}:.*\d{1,4}\])\s*(\S+(?:\s+\S+)*)?\s*/,
    tagLine: /\[(ver|ti|ar|al|offset|by|kuwo):\s*(\S+(?:\s+\S+)*)\s*\]/,
    wordTimeAll: /<(-?\d+),(-?\d+)(?:,-?\d+)?>/g,
    wordTime: /<(-?\d+),(-?\d+)(?:,-?\d+)?>/,
  },
  offset: 1,
  offset2: 1,
  isOK: false,
  lines: [],
  tags: [],
  getWordInfo(str, str2, prevWord) {
    const offset = parseInt(str)
    const offset2 = parseInt(str2)
    let startTime = Math.abs((offset + offset2) / (this.offset * 2))
    let endTime = Math.abs((offset - offset2) / (this.offset2 * 2)) + startTime
    if (prevWord) {
      if (startTime < prevWord.endTime) {
        prevWord.endTime = startTime
        if (prevWord.startTime > prevWord.endTime) {
          prevWord.startTime = prevWord.endTime
        }

        prevWord.newTimeStr = `<${prevWord.startTime},${prevWord.endTime - prevWord.startTime}>`
        // console.log(prevWord)
      }
    }
    return {
      startTime,
      endTime,
      timeStr: `<${startTime},${endTime - startTime}>`,
    }
  },
  parseLine(line) {
    if (line.length < 6) return
    let result = this.rxps.wordLine.exec(line)
    if (result) {
      const time = result[1]
      let words = result[2]
      if (words == null) {
        words = ''
      }
      const wordTimes = words.match(this.rxps.wordTimeAll)
      if (!wordTimes) return
      // console.log(wordTimes)
      let preTimeInfo
      for (const timeStr of wordTimes) {
        const result = this.rxps.wordTime.exec(timeStr)
        const wordInfo = this.getWordInfo(result[1], result[2], preTimeInfo)
        words = words.replace(timeStr, wordInfo.timeStr)
        if (preTimeInfo?.newTimeStr)
          words = words.replace(preTimeInfo.timeStr, preTimeInfo.newTimeStr)
        preTimeInfo = wordInfo
      }
      this.lines.push(time + words)
      return
    }
    result = this.rxps.tagLine.exec(line)
    if (!result) return
    if (result[1] == 'kuwo') {
      let content = result[2]
      if (content != null && content.includes('][')) {
        content = content.substring(0, content.indexOf(']['))
      }
      const valueOf = parseInt(content, 8)
      this.offset = Math.trunc(valueOf / 10)
      this.offset2 = Math.trunc(valueOf % 10)
      if (
        this.offset == 0 ||
        Number.isNaN(this.offset) ||
        this.offset2 == 0 ||
        Number.isNaN(this.offset2)
      ) {
        this.isOK = false
      }
    } else {
      this.tags.push(line)
    }
  },
  parse(lrc) {
    // console.log(lrc)
    const lines = lrc.split(/\r\n|\r|\n/)
    const tools = Object.create(this)
    tools.isOK = true
    tools.offset = 1
    tools.offset2 = 1
    tools.lines = []
    tools.tags = []

    for (const line of lines) {
      if (!tools.isOK) throw new Error('failed')
      tools.parseLine(line)
    }
    if (!tools.lines.length) return ''
    let lrcs = tools.lines.join('\n')
    if (tools.tags.length) lrcs = `${tools.tags.join('\n')}\n${lrcs}`
    // console.log(lrcs)
    return lrcs
  },
}

// const createAesEncrypt = (buffer, mode, key, iv) => {
//   const cipher = createCipheriv(mode, key, iv)
//   return Buffer.concat([cipher.update(buffer), cipher.final()])
// }

// const createAesDecrypt = (buffer, mode, key, iv) => {
//   const cipher = createDecipheriv(mode, key, iv)
//   return Buffer.concat([cipher.update(buffer), cipher.final()])
// }

const wbdCrypto = {
  aesMode: 'aes-128-ecb',
  // aesKey: Buffer.from([112, 87, 39, 61, 199, 250, 41, 191, 57, 68, 45, 114, 221, 94, 140, 228], 'binary'),
  aesKey: 'cFcnPcf6Kb85RC1y3V6M5A==',
  aesIv: '',
  appId: 'y67sprxhhpws',
  decodeData(base64Result) {
    // const data = Buffer.from(decodeURIComponent(base64Result), 'base64')
    // return JSON.parse(createAesDecrypt(data, this.aesMode, this.aesKey, this.aesIv).toString())
    const data = decodeURIComponent(base64Result)
    return JSON.parse(aesDecryptSync(data, this.aesKey, this.aesIv, AES_MODE.ECB_128_NoPadding))
  },
  createSign(data, time) {
    const str = `${this.appId}${data}${time}`
    return toMD5(str).toUpperCase()
  },
  buildParam(jsonData) {
    // const data = Buffer.from(JSON.stringify(jsonData))
    // const time = Date.now()

    // const encodeData = createAesEncrypt(data, this.aesMode, this.aesKey, this.aesIv).toString('base64')
    const data = Buffer.from(JSON.stringify(jsonData)).toString('base64')
    const time = Date.now()

    const encodeData = aesEncryptSync(data, this.aesKey, this.aesIv, AES_MODE.ECB_128_NoPadding)
    const sign = this.createSign(encodeData, time)

    return `data=${encodeURIComponent(encodeData)}&time=${time}&appId=${this.appId}&sign=${sign}`
  },
}


exports.objStr2JSON=objStr2JSON;
exports.formatSinger=formatSinger;
exports.matchToken=matchToken;
exports.lrcTools=lrcTools;
exports.wbdCrypto=wbdCrypto;
},
"utils/musicSdk/utils":function(module,exports){
const { stringMd5 }=__require("@external/react-native-quick-md5");
const { decodeName }=__require("utils/index");
const settingState=__default(__require("store/setting/state"));
const {logPlugin}=__require("@external/@babel/preset-env/lib/debug");

/**
 * 获取音乐音质
 * @param {*} info
 * @param {*} type
 */

const QUALITYS = ['master', 'atmos_plus', 'atmos', 'hires', 'flac', '320k', '192k', '128k']
const getMusicType = (info, type) => {
  const list = global.lx.qualityList[info.source]
  if (!list) return '128k'
  if (!list.includes(type)) type = list[list.length - 1]
  const rangeType = QUALITYS.slice(QUALITYS.indexOf(type))
  for (const type of rangeType) {
    if (info._types[type]) return type
  }
  return '128k'
}

const toMD5 = (str) => stringMd5(str)

/**
 * 格式化歌手
 * @param singers 歌手数组
 * @param nameKey 歌手名键值
 * @param join 歌手分割字符
 */
const formatSingerName = (singers, nameKey = 'name', join = '、') => {
  if (Array.isArray(singers)) {
    const singer = []
    singers.forEach((item) => {
      let name = item[nameKey]
      if (!name) return
      singer.push(name)
    })
    return decodeName(singer.join(join))
  }
  return decodeName(String(singers ?? ''))
}

/**
 * 根据当前激活的自定义API配置，解析音质的别名。
 * 例如，如果应用请求 'hires'，但API配置只支持 'flac24bit'，则将其映射回去。
 * @param {LX.OnlineSource} source 音乐源ID, e.g., 'kw', 'wy'
 * @param {LX.Quality} type 应用请求的音质类型
 * @returns {LX.Quality} 应该传递给API的实际音质类型
 */
const resolveQualityAlias = (source, type) => {
  const activeApiId = settingState.setting['common.apiSource'];
  // 此逻辑仅适用于用户自定义API
  if (!/^user_api/.test(activeApiId)) {
    console.log(`[LX Music SDK] No custom API detected (activeApiId: '${activeApiId}'), skipping quality alias resolution.`);
    return type;
  }
  const supportedQualities = global.lx.qualityList[source];
  // console.log(`[LX Music SDK] Supported qualities for source '${source}':`, supportedQualities);
  // 如果没有找到该源的音质配置，则不进行转换
  if (!supportedQualities) {
    console.log(`[LX Music SDK] No quality configuration found for source '${source}', skipping quality alias resolution.`);
    return type;
  }
  // 处理 'hires' 与 'flac24bit' 的别名情况
  if (
    type === 'hires' &&
    !supportedQualities.includes('hires')
  ) {
    console.log(`[LX Music SDK] Resolving quality alias for source '${source}': 'hires' -> 'flac24bit'`);
    return 'flac24bit';
  }

  return type; // 如果没有匹配的别名规则，返回原始类型
};


exports.QUALITYS=QUALITYS;
exports.getMusicType=getMusicType;
exports.toMD5=toMD5;
exports.formatSingerName=formatSingerName;
exports.resolveQualityAlias=resolveQualityAlias;
},
"utils/musicSdk/kg/musicSearch":function(module,exports){
const { httpFetch }=__require("utils/request");
const { decodeName, formatPlayTime }=__require("utils/index");
const { formatSingerName }=__require("utils/musicSdk/utils");
const { getBatchMusicQualityInfo }=__require("utils/musicSdk/kg/quality_detail");

module.exports.default = {
  limit: 30,
  total: 0,
  page: 0,
  allPage: 1,
  musicSearch(str, page, limit) {
    const searchRequest = httpFetch(
      `https://songsearch.kugou.com/song_search_v2?keyword=${encodeURIComponent(
        str
      )}&page=${page}&pagesize=${limit}&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&privilege_filter=0&area_code=1`
    )
    return searchRequest.promise.then(({ body }) => body)
  },
  async handleResult(rawData) {
    let ids = new Set()
    const items = []

    rawData.forEach((item) => {
      const key = item.Audioid + item.FileHash
      if (!ids.has(key)) {
        ids.add(key)
        items.push(item)
      }

      for (const childItem of item.Grp || []) {
        const childKey = childItem.Audioid + childItem.FileHash
        if (!ids.has(childKey)) {
          ids.add(childKey)
          items.push(childItem)
        }
      }
    })

    const hashList = items.map((item) => item.FileHash)

    let qualityInfoMap = {}
    try {
      const qualityInfoRequest = getBatchMusicQualityInfo(hashList)
      qualityInfoMap = await qualityInfoRequest.promise
    } catch (error) {
      console.error('Failed to fetch quality info:', error)
    }

    return items.map((item) => {
      const { types = [], _types = {} } = qualityInfoMap[item.FileHash] || {}

      return {
        singer: decodeName(formatSingerName(item.Singers, 'name')),
        name: decodeName(item.SongName),
        albumName: decodeName(item.AlbumName),
        albumId: item.AlbumID,
        songmid: item.Audioid,
        source: 'kg',
        interval: formatPlayTime(item.Duration),
        _interval: item.Duration,
        img: item.Image ? item.Image.replace('{size}', '480') : null,
        lrc: null,
        otherSource: null,
        hash: item.FileHash,
        types,
        _types,
        typeUrl: {},
      }
    })
  },
  search(str, page = 1, limit, retryNum = 0) {
    if (++retryNum > 3) return Promise.reject(new Error('try max num'))
    if (limit == null) limit = this.limit

    return this.musicSearch(str, page, limit).then(async (result) => {
      if (!result || result.error_code !== 0) return this.search(str, page, limit, retryNum)

      let list = await this.handleResult(result.data.lists)

      if (list == null) return this.search(str, page, limit, retryNum)

      this.total = result.data.total
      this.page = page
      this.allPage = Math.ceil(this.total / limit)

      return Promise.resolve({
        list,
        allPage: this.allPage,
        limit,
        total: this.total,
        source: 'kg',
      })
    })
  },
}


},
"utils/musicSdk/kg/quality_detail":function(module,exports){
const { httpFetch }=__require("utils/request");
const { dnsLookup }=__require("utils/musicSdk/utils");
const { headers, timeout }=__require("utils/musicSdk/options");
const { sizeFormate, decodeName, formatPlayTime }=__require("utils/index");
const { formatSingerName }=__require("utils/musicSdk/utils");

const getBatchMusicQualityInfo = (hashList) => {
  const resources = hashList.map((hash) => ({
    id: 0,
    type: 'audio',
    hash,
  }))

  console.log(resources)

  const requestObj = httpFetch(
    `https://gateway.kugou.com/goodsmstore/v1/get_res_privilege?appid=1005&clientver=20049&clienttime=${Date.now()}&mid=NeZha`,
    {
      method: 'post',
      timeout,
      headers,
      body: {
        behavior: 'play',
        clientver: '20049',
        resource: resources,
        area_code: '1',
        quality: '128',
        qualities: [
          '128',
          '320',
          'flac',
          'high',
          'dolby',
          'viper_atmos',
          'viper_tape',
          'viper_clear',
        ],
      },
      
      family: 4,
    }
  )

  const qualityInfoMap = {}

  requestObj.promise = requestObj.promise.then(({ statusCode, body }) => {
    if (statusCode != 200 || body.error_code != 0)
      return Promise.reject(new Error('获取音质信息失败'))

    body.data.forEach((songData, index) => {
      const hash = hashList[index]
      const types = []
      const _types = {}

      if (!songData || !songData.relate_goods) return

      for (const quality_data of songData.relate_goods) {
        if (quality_data.quality === '128') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: '128k', size, hash: quality_data.hash })
          _types['128k'] = {
            size,
            hash: quality_data.hash,
          }
        }
        if (quality_data.quality === '320') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: '320k', size, hash: quality_data.hash })
          _types['320k'] = {
            size,
            hash: quality_data.hash,
          }
        }
        if (quality_data.quality === 'flac') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: 'flac', size, hash: quality_data.hash })
          _types.flac = {
            size,
            hash: quality_data.hash,
          }
        }
        if (quality_data.quality === 'high') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: 'hires', size, hash: quality_data.hash })
          _types.hires = {
            size,
            hash: quality_data.hash,
          }
        }
        if (quality_data.quality === 'viper_clear') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: 'master', size, hash: quality_data.hash })
          _types.master = {
            size,
            hash: quality_data.hash,
          }
        }
        if (quality_data.quality === 'viper_atmos') {
          let size = sizeFormate(quality_data.info.filesize)
          types.push({ type: 'atmos', size, hash: quality_data.hash })
          _types.atmos = {
            size,
            hash: quality_data.hash,
          }
        }
      }

      qualityInfoMap[hash] = { types, _types }
    })

    return qualityInfoMap
  })

  return requestObj
}

const getHashFromItem = (item) => {
  if (item.hash) return item.hash
  if (item.FileHash) return item.FileHash
  if (item.audio_info && item.audio_info.hash) return item.audio_info.hash
  return null
}

const filterData = async (rawList, options = {}) => {
  let processedList = rawList

  if (options.removeDuplicates) {
    let ids = new Set()
    processedList = rawList.filter((item) => {
      if (!item) return false
      const audioId = item.audio_info?.audio_id || item.audio_id
      if (ids.has(audioId)) return false
      ids.add(audioId)
      return true
    })
  }

  const hashList = processedList.map((item) => getHashFromItem(item)).filter((hash) => hash)

  const qualityInfoRequest = getBatchMusicQualityInfo(hashList)
  let qualityInfoMap = {}

  try {
    qualityInfoMap = await qualityInfoRequest.promise
  } catch (error) {
    console.error('Failed to fetch quality info:', error)
  }

  return processedList.map((item) => {
    const hash = getHashFromItem(item)
    const { types = [], _types = {} } = qualityInfoMap[hash] || {}

    if (item.audio_info) {
      return {
        name: decodeName(item.songname),
        singer: decodeName(item.author_name),
        albumName: decodeName(item.album_info?.album_name || item.remark),
        albumId: item.album_info.album_id,
        songmid: item.audio_info.audio_id,
        source: 'kg',
        interval: options.fix
          ? formatPlayTime(parseInt(item.audio_info.timelength) / 1000)
          : formatPlayTime(parseInt(item.audio_info.timelength)),
        img: item.album_info?.sizable_cover?.replace('{size}', '480') ?? null,
        lrc: null,
        hash: item.audio_info.hash,
        otherSource: null,
        types,
        _types,
        typeUrl: {},
      }
    }

    return {
      name: decodeName(item.songname),
      singer: decodeName(item.singername) || formatSingerName(item.authors, 'author_name'),
      albumName: decodeName(item.album_name || item.remark),
      albumId: item.album_id,
      songmid: item.audio_id,
      source: 'kg',
      interval: options.fix ? formatPlayTime(item.duration / 1000) : formatPlayTime(item.duration),
      img: (item.album_sizable_cover || item.album_info?.sizable_cover || item.imgurl)?.replace('{size}', '480') ?? null,
      lrc: null,
      hash: item.hash,
      types,
      _types,
      typeUrl: {},
    }
  })
}


exports.getBatchMusicQualityInfo=getBatchMusicQualityInfo;
exports.getHashFromItem=getHashFromItem;
exports.filterData=filterData;
},
"utils/musicSdk/options":function(module,exports){
const bHh = '624868746c'

const headers = {
  [bHh]: [bHh],
}

const timeout = 15000


exports.bHh=bHh;
exports.headers=headers;
exports.timeout=timeout;
},
"utils/musicSdk/tx/musicSearch":function(module,exports){
const { formatPlayTime, sizeFormate }=__require("utils/index");
const { formatSingerName }=__require("utils/musicSdk/utils");
const { signRequest }=__require("utils/musicSdk/tx/utils/index");

module.exports.default = {
  limit: 50,
  total: 0,
  page: 0,
  allPage: 1,
  successCode: 0,
  musicSearch(str, page, limit, retryNum = 0, searchType = 0) {
    if (retryNum > 5) return Promise.reject(new Error('搜索失败'))
    const searchRequest = signRequest({
      comm: {
        ct: '11',
        cv: '14090508',
        v: '14090508',
        tmeAppID: 'qqmusic',
        phonetype: 'EBG-AN10',
        deviceScore: '553.47',
        devicelevel: '50',
        newdevicelevel: '20',
        rom: 'HuaWei/EMOTION/EmotionUI_14.2.0',
        os_ver: '12',
        OpenUDID: '0',
        OpenUDID2: '0',
        QIMEI36: '0',
        udid: '0',
        chid: '0',
        aid: '0',
        oaid: '0',
        taid: '0',
        tid: '0',
        wid: '0',
        uid: '0',
        sid: '0',
        modeSwitch: '6',
        teenMode: '0',
        ui_mode: '2',
        nettype: '1020',
        v4ip: '',
      },
      req: {
        module: 'music.search.SearchCgiService',
        method: 'DoSearchForQQMusicMobile',
        param: {
          search_type: searchType,
          searchid: Math.random().toString().slice(2),
          query: str,
          page_num: page,
          num_per_page: limit,
          highlight: 0,
          nqc_flag: 0,
          multi_zhida: 0,
          cat: 2,
          grp: 1,
          sin: 0,
          sem: 0,
        },
      },
    })
    return searchRequest.then(({ body }) => {
      if (!body || !body.req || body.code != this.successCode || body.req.code != this.successCode) {
        return this.musicSearch(str, page, limit, ++retryNum, searchType)
      }
      return body.req.data
    })
  },
  handleResult(rawList) {
    if (!rawList || !Array.isArray(rawList)) return []
    const list = []
    rawList.forEach((item) => {
      if (!item.file?.media_mid) return

      let types = []
      let _types = {}
      const file = item.file
      if (file.size_128mp3 != 0) {
        let size = sizeFormate(file.size_128mp3)
        types.push({ type: '128k', size })
        _types['128k'] = {
          size,
        }
      }
      if (file.size_320mp3 !== 0) {
        let size = sizeFormate(file.size_320mp3)
        types.push({ type: '320k', size })
        _types['320k'] = {
          size,
        }
      }
      if (file.size_flac !== 0) {
        let size = sizeFormate(file.size_flac)
        types.push({ type: 'flac', size })
        _types.flac = {
          size,
        }
      }
      if (file.size_hires !== 0) {
        let size = sizeFormate(file.size_hires)
        types.push({ type: 'hires', size })
        _types.hires = {
          size,
        }
      }
      if ((file.size_new?.[1] ?? 0) !== 0) {
        let size = sizeFormate(file.size_new[1])
        types.push({ type: 'atmos', size })
        _types.atmos = {
          size,
        }
      }
      if ((file.size_new?.[2] ?? 0) !== 0) {
        let size = sizeFormate(file.size_new[2])
        types.push({ type: 'atmos_plus', size })
        _types.atmos_plus = {
          size,
        }
      }
      if ((file.size_new?.[0] ?? 0) !== 0) {
        let size = sizeFormate(file.size_new[0])
        types.push({ type: 'master', size })
        _types.master = {
          size,
        }
      }
      let albumId = ''
      let albumName = ''
      if (item.album) {
        albumName = item.album.name
        albumId = item.album.mid
      }
      list.push({
        singer: formatSingerName(item.singer, 'name'),
        name: item.title,
        albumName,
        albumId,
        source: 'tx',
        interval: formatPlayTime(item.interval),
        songId: item.id,
        albumMid: item.album?.mid ?? '',
        strMediaMid: item.file.media_mid,
        vid: item.mv?.vid || item.vid || '',
        songmid: item.mid,
        img:
          albumId === '' || albumId === '空'
            ? item.singer?.length
              ? `https://y.gtimg.cn/music/photo_new/T001R500x500M000${item.singer[0].mid}.jpg`
              : ''
            : `https://y.gtimg.cn/music/photo_new/T002R500x500M000${albumId}.jpg`,
        types,
        _types,
        typeUrl: {},
      })
    })
    return list
  },
  search(str, page = 1, limit) {
    if (limit == null) limit = this.limit
    return this.musicSearch(str, page, limit).then(({ body, meta }) => {
      let list = this.handleResult(body.item_song)

      this.total = meta.estimate_sum
      this.page = page
      this.allPage = Math.ceil(this.total / limit)

      return Promise.resolve({
        list,
        allPage: this.allPage,
        limit,
        total: this.total,
        source: 'tx',
      })
    })
  },
}


},
"utils/musicSdk/tx/utils/index":function(module,exports){
const { httpFetch }=__require("utils/request");
const { zzcSign }=__require("utils/musicSdk/tx/utils/crypto");

const signRequest = async(data) => {
  const sign = await zzcSign(JSON.stringify(data))
  return httpFetch(`https://u.y.qq.com/cgi-bin/musics.fcg?sign=${sign}`, {
    method: 'post',
    headers: {
      'User-Agent': 'QQMusic 14090508(android 12)',
    },
    body: data,
  }).promise
}


exports.signRequest=signRequest;
},
"utils/musicSdk/tx/utils/crypto":function(module,exports){
const { hashSHA1 }=__require("utils/nativeModules/crypto");

const PART_1_INDEXES = [23, 14, 6, 36, 16, 40, 7, 19]
const PART_2_INDEXES = [16, 1, 32, 12, 19, 27, 8, 5]
const SCRAMBLE_VALUES = [89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179]

function pickHashByIdx(hash, indexes) {
  return indexes.map((idx) => hash[idx]).join('')
}

function base64Encode(data) {
  return Buffer.from(data)
    .toString('base64')
    .replace(/[\\/+=]/g, '')
}

async function zzcSign(text) {
  const hash = await hashSHA1(text)
  const part1 = pickHashByIdx(hash, PART_1_INDEXES)
  const part2 = pickHashByIdx(hash, PART_2_INDEXES)
  const part3 = SCRAMBLE_VALUES.map((value, i) => value ^ parseInt(hash.slice(i * 2, i * 2 + 2), 16))
  const b64Part = base64Encode(part3).replace(/[\\/+=]/g, '')
  return `zzc${part1}${b64Part}${part2}`.toLowerCase()
}


exports.zzcSign=zzcSign;
},
"utils/musicSdk/wy/musicSearch":function(module,exports){
const { httpFetch }=__require("utils/request");
const { sizeFormate, formatPlayTime }=__require("utils/index");
const { eapiRequest }=__require("utils/musicSdk/wy/utils/index");
const settingState=__default(__require("store/setting/state"));
const musicDetailApi=__default(__require("utils/musicSdk/wy/musicDetail"));

const NETEASE_SONG_ID_RXP = /(?:https?:\/\/)?(?:y\.)?music\.163\.com\/(?:m\/)?song\?id=(\d+)/i

const safeDecode = value => {
  try {
    return decodeURIComponent(value)
  } catch {
    return value
  }
}

const extractSongId = value => {
  if (!value) return null
  const text = safeDecode(value)
  const match = text.match(NETEASE_SONG_ID_RXP) || value.match(NETEASE_SONG_ID_RXP)
  return match ? match[1] : null
}

const getFirstSerpApiSongId = result => {
  const list = Array.isArray(result?.organic_results) ? result.organic_results : []
  for (const item of list) {
    const songId = extractSongId(item.link) || extractSongId(item.redirect_link)
    if (songId) return songId
  }
  return null
}

const uniqueListBySongId = list => {
  const ids = new Set()
  return list.filter(item => {
    const id = String(item.songmid || item.meta?.songId || item.id || '')
    if (!id || ids.has(id)) return false
    ids.add(id)
    return true
  })
}

module.exports.default = {
  limit: 30,
  total: 0,
  page: 0,
  allPage: 1,

  musicSearch(str, page, limit) {
    const searchRequest = httpFetch(
      `https://music.163.com/api/cloudsearch/pc?s=${encodeURIComponent(str)}&type=1&limit=${limit}&offset=${limit * (page - 1)}`,
      { accountCookie: false }
    )
    return searchRequest.promise.then(({ body, statusCode }) => {
      if (statusCode !== 200) throw new Error('网易云搜索请求失败（HTTP ' + statusCode + '）')
      return body
    })
  },

  async searchBySerpApi(str) {
    const apiKey = settingState.setting['common.wy_serpapi_key']?.trim()
    if (!apiKey) return []

    try {
      const query = `${str} site:music.163.com`
      const requestObj = httpFetch(
        `https://serpapi.com/search.json?engine=google&google_domain=google.com&hl=zh-cn&num=10&q=${encodeURIComponent(query)}&api_key=${encodeURIComponent(apiKey)}`,
        { method: 'get', timeout: 20000 }
      )
      const { body, statusCode } = await requestObj.promise
      if (statusCode !== 200) throw new Error(`SerpApi status ${statusCode}`)

      const songId = getFirstSerpApiSongId(body)
      if (!songId) return []

      const detail = await musicDetailApi.getList([songId])
      return detail?.list || []
    } catch (error) {
      console.log('wy serpapi search failed:', error.message)
      return []
    }
  },

  getSinger(singers) {
    return Array.isArray(singers) ? singers.map(singer => singer?.name).filter(Boolean).join('、') : ''
  },

  // handleResult(rawList) {
  //   if (!rawList) return []
  //
  //   return Promise.all(
  //     rawList.map(async (item) => {
  //       const types = []
  //       const _types = {}
  //       let size
  //
  //       try {
  //         const requestObj = httpFetch(
  //           `https://music.163.com/api/song/music/detail/get?songId=${item.id}`,
  //           {
  //             method: 'get',
  //             headers: {
  //               'User-Agent':
  //                 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
  //               origin: 'https://music.163.com',
  //             },
  //           }
  //         )
  //
  //         const { body, statusCode } = await requestObj.promise
  //
  //         if (statusCode !== 200 || !body || body.code !== 200) {
  //           throw new Error('Failed to get song quality information')
  //         }
  //
  //         if (body.data.jm && body.data.jm.size) {
  //           size = sizeFormate(body.data.jm.size)
  //           types.push({ type: 'master', size })
  //           _types.master = { size }
  //         }
  //         if (body.data.db && body.data.db.size) {
  //           size = sizeFormate(body.data.db.size)
  //           types.push({ type: 'dolby', size })
  //           _types.dolby = { size }
  //         }
  //         if (body.data.hr && body.data.hr.size) {
  //           size = sizeFormate(body.data.hr.size)
  //           types.push({ type: 'hires', size })
  //           _types.hires = { size }
  //         }
  //         if (body.data.sq && body.data.sq.size) {
  //           size = sizeFormate(body.data.sq.size)
  //           types.push({ type: 'flac', size })
  //           _types.flac = { size }
  //         }
  //         if (body.data.h && body.data.h.size) {
  //           size = sizeFormate(body.data.h.size)
  //           types.push({ type: '320k', size })
  //           _types['320k'] = { size }
  //         }
  //         if (body.data.m && body.data.m.size) {
  //           size = sizeFormate(body.data.m.size)
  //           types.push({ type: '128k', size })
  //           _types['128k'] = { size }
  //         } else if (body.data.l && body.data.l.size) {
  //           size = sizeFormate(body.data.l.size)
  //           types.push({ type: '128k', size })
  //           _types['128k'] = { size }
  //         }
  //
  //         types.reverse()
  //
  //         return {
  //           singer: this.getSinger(item.ar),
  //           artists: item.ar,
  //           name: item.name,
  //           fee: item.fee,
  //           alias: item.alia && item.alia.length ? item.alia[0] : '',
  //           albumName: item.al.name,
  //           albumId: item.al.id,
  //           source: 'wy',
  //           interval: formatPlayTime(item.dt / 1000),
  //           songmid: item.id,
  //           img: item.al.picUrl,
  //           lrc: null,
  //           types,
  //           _types,
  //           typeUrl: {},
  //           meta: {
  //             songId: item.id,
  //             albumName: item.al.name,
  //             albumId: item.al.id,
  //             picUrl: item.al.picUrl,
  //             qualitys: types,
  //             _qualitys: _types,
  //             fee: item.fee,
  //             originCoverType: item.originCoverType,
  //           },
  //         }
  //       } catch (error) {
  //         console.error(error.message)
  //         return null
  //       }
  //     })
  //   )
  // },
  handleResult(rawList) {
    if (!Array.isArray(rawList)) return []

    return rawList.map(resource => {
      const item = resource?.baseInfo?.simpleSongData ?? resource?.simpleSongData ?? resource
      if (!item || !item.name || !/^\d+$/.test(String(item.id ?? ''))) return null
      const album = item.al ?? item.album ?? {}
      const artists = Array.isArray(item.ar) ? item.ar : Array.isArray(item.artists) ? item.artists : []

      const types = [];
      const _types = {};
      let size;

      if (item.hr) {
        size = sizeFormate(item.hr.size);
        types.push({ type: 'hires', size });
        _types.hires = { size };
      }
      if (item.sq) {
        size = sizeFormate(item.sq.size);
        types.push({ type: 'flac', size });
        _types.flac = { size };
      }
      if (item.h) {
        size = sizeFormate(item.h.size);
        types.push({ type: '320k', size });
        _types['320k'] = { size };
      }
      if (item.m && !_types['128k']) {
        size = sizeFormate(item.m.size);
        types.push({ type: '128k', size });
        _types['128k'] = { size };
      }
      if (item.l && !_types['128k']) {
        size = sizeFormate(item.l.size);
        types.push({ type: '128k', size });
        _types['128k'] = { size };
      }
      types.reverse();

      return {
        singer: this.getSinger(artists),
        artists,
        name: item.name,
        fee: item.fee,
        alias: item.alia && item.alia.length ? item.alia[0] : '',
        albumName: album.name || '',
        albumId: album.id || '',
        source: 'wy',
        interval: formatPlayTime((item.dt ?? item.duration ?? 0) / 1000),
        songmid: item.id,
        img: album.picUrl || '',
        lrc: null,
        types,
        _types,
        typeUrl: {},
        meta: {
          songId: item.id,
          albumName: album.name || '',
          albumId: album.id || '',
          picUrl: album.picUrl || '',
          qualitys: types,
          _qualitys: _types,
          fee: item.fee,
          originCoverType: item.originCoverType,
          noCopyrightRcmd: item.noCopyrightRcmd,
          mv: item.mv,
        },
      }
    }).filter(Boolean)
  },

  async search(str, page = 1, limit = this.limit, _retryNum = 0, options = {}) {
    const body = await this.musicSearch(str, page, limit)
    const result = body?.['/api/search/song/list/page'] ?? body
    const code = Number(result?.code)
    if (!result || code !== 200) {
      const status = Number.isInteger(code) && code > 0 && code < 100000 ? '（状态 ' + code + '）' : ''
      throw new Error('网易云搜索暂未返回可用结果' + status)
    }
    const data = result.data ?? result.result
    const raw = Array.isArray(data?.resources)
      ? data.resources.map(resource => resource?.baseInfo?.simpleSongData ?? resource?.simpleSongData).filter(Boolean)
      : data?.songs
    const count = data?.totalCount ?? data?.songCount
    if (!Array.isArray(raw) && count !== 0 && count !== '0') throw new Error('网易云搜索返回了无法识别的数据')
    let list = this.handleResult(raw)
    if (page === 1 && options.enableSerpApi) {
      const serpList = await this.searchBySerpApi(str)
      if (serpList.length) list = uniqueListBySongId([...serpList, ...list])
    }
    const total = Math.max(Number(count) || 0, (page - 1) * limit + list.length)
    return { list, allPage: Math.ceil(total / limit), limit, total, source: 'wy' }
  },

  searchSinger(str, page = 1, limit = 20, retryNum = 0) {
    if (++retryNum > 3) return Promise.reject(new Error('try max num'))
    const searchRequest = eapiRequest('/api/cloudsearch/pc', {
      s: str,
      type: 100,
      limit,
      total: page === 1,
      offset: limit * (page - 1),
    })
    return searchRequest.promise.then(({ body: result }) => {
      if (!result || result.code !== 200) return this.searchSinger(str, page, limit, retryNum)
      const list = this.handleSingerResult(result.result.artists)
      return {
        list,
        total: result.result.artistCount || 0,
        allPage: Math.ceil((result.result.artistCount || 0) / limit),
        limit,
        source: 'wy',
      }
    })
  },

  searchAlbum(str, page = 1, limit = 20, retryNum = 0) {
    if (++retryNum > 3) return Promise.reject(new Error('try max num'))
    const searchRequest = eapiRequest('/api/cloudsearch/pc', {
      s: str,
      type: 10,
      limit,
      total: page === 1,
      offset: limit * (page - 1),
    })
    return searchRequest.promise.then(({ body: result }) => {
      if (!result || result.code !== 200) return this.searchAlbum(str, page, limit, retryNum)
      const list = this.handleAlbumResult(result.result.albums)
      return {
        list,
        total: result.result.albumCount || 0,
        allPage: Math.ceil((result.result.albumCount || 0) / limit),
        limit,
        source: 'wy',
      }
    })
  },
  handleSingerResult(rawList) {
    if (!rawList) return []
    return rawList.map(item => ({
      id: item.id,
      name: item.name,
      picUrl: item.picUrl,
      alias: item.alias,
      albumSize: item.albumSize,
      source: 'wy',
    }))
  },

  handleAlbumResult(rawList) {
    if (!rawList) return []
    return rawList.map(item => ({
      id: item.id,
      name: item.name,
      picUrl: item.picUrl,
      artistName: item.artist.name,
      artistId: item.artist.id,
      size: item.size,
      publishTime: item.publishTime,
      source: 'wy',
    }))
  },

}


},
"utils/musicSdk/wy/utils/index":function(module,exports){
const { httpFetch }=__require("utils/request");
const { eapi }=__require("utils/musicSdk/wy/utils/crypto");

const eapiRequest = (url, data) => {
  return httpFetch('https://interface.music.163.com/eapi/batch', {
    method: 'post',
    headers: {
      'User-Agent':
        'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
      origin: 'https://music.163.com',
      // cookie: '',
    },
    form: eapi(url, data),
  })
  // requestObj.promise = requestObj.promise.then(({ body }) => {
  //   // console.log(raw)
  //   console.log(body)
  //   // console.log(eapiDecrypt(raw))
  //   // return eapiDecrypt(raw)
  //   return body
  // })
  // return requestObj
}


exports.eapiRequest=eapiRequest;
},
"utils/musicSdk/wy/utils/crypto":function(module,exports){
// https://github.com/Binaryify/NeteaseCloudMusicApi/blob/master/util/crypto.js
const { btoa }=__require("@external/react-native-quick-base64");
const {
  aesEncryptSync,
  aesDecryptSync,
  rsaEncryptSync,
  AES_MODE,
  RSA_PADDING,
}=__require("utils/nativeModules/crypto");
const { toMD5 }=__require("utils/musicSdk/utils");
const iv = btoa('0102030405060708')
const presetKey = btoa('0CoJUm6Qyw8W8jud')
const linuxapiKey = btoa('rFgB&h#%2?^eDg:Q')
// const base62 = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'
const publicKey =
  '-----BEGIN PUBLIC KEY-----\nMIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB\n-----END PUBLIC KEY-----'
const eapiKey = btoa('e82ckenh8dichen8')

const aesEncrypt = (b64, mode, key, iv) => {
  // console.log(b64, mode, key, iv)
  // const cipher = createCipheriv(mode, key, iv)
  // return Buffer.concat([cipher.update(buffer), cipher.final()])
  return aesEncryptSync(b64, key, iv, mode)
}

const aesDecrypt = (b64, mode, key, iv) => {
  // let decipher = createDecipheriv(mode, key, iv)
  // return Buffer.concat([decipher.update(b64), decipher.final()])
  return aesDecryptSync(b64, key, iv, mode)
}

const rsaEncrypt = (buffer, key) => {
  buffer = Buffer.concat([Buffer.alloc(128 - buffer.length), buffer])
  return Buffer.from(
    rsaEncryptSync(buffer.toString('base64'), key, RSA_PADDING.NoPadding),
    'base64'
  )
}

const weapi = (object) => {
  const text = JSON.stringify(object)
  console.log(object)
  const secretKey = Array.from(lx.utils.crypto.randomBytes(16), b => 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'[b % 62]).join('')
  return {
    params: aesEncrypt(
      btoa(
        aesEncrypt(
          Buffer.from(text).toString('base64'),
          AES_MODE.CBC_128_PKCS7Padding,
          presetKey,
          iv
        )
      ),
      AES_MODE.CBC_128_PKCS7Padding,
      btoa(secretKey),
      iv
    ),
    encSecKey: rsaEncrypt(Buffer.from(secretKey).reverse(), publicKey).toString('hex'),
  }
}

const linuxapi = (object) => {
  const text = JSON.stringify(object)
  return {
    eparams: Buffer.from(
      aesEncrypt(Buffer.from(text).toString('base64'), AES_MODE.ECB_128_NoPadding, linuxapiKey, ''),
      'base64'
    )
      .toString('hex')
      .toUpperCase(),
  }
}

const eapi = (url, object) => {
  const text = typeof object === 'object' ? JSON.stringify(object) : object
  const message = `nobody${url}use${text}md5forencrypt`
  const digest = toMD5(message)
  const data = `${url}-36cd479b6b5-${text}-36cd479b6b5-${digest}`
  return {
    params: Buffer.from(
      aesEncrypt(Buffer.from(data).toString('base64'), AES_MODE.ECB_128_NoPadding, eapiKey, ''),
      'base64'
    )
      .toString('hex')
      .toUpperCase(),
  }
}

const eapiDecrypt = (cipherBuffer) => {
  return aesDecrypt(cipherBuffer, AES_MODE.ECB_128_NoPadding, eapiKey, '').toString()
}


exports.weapi=weapi;
exports.linuxapi=linuxapi;
exports.eapi=eapi;
exports.eapiDecrypt=eapiDecrypt;
},
"utils/musicSdk/wy/musicDetail":function(module,exports){
const { httpFetch }=__require("utils/request");
const { weapi }=__require("utils/musicSdk/wy/utils/crypto");
const {dateFormat, formatPlayTime, sizeFormate}=__require("utils/index");
const { getBatchMusicQualityInfo }=__require("utils/musicSdk/wy/quality_detail");
const { updateListMusics }=__require("core/list");
const playerState=__default(__require("store/player/state"));
const {allMusicList}=__require("utils/listManage");

const fetchingDetails = new Set()

const getAlias = item => {
  const aliases = Array.isArray(item.alia)
    ? item.alia
    : Array.isArray(item.alias)
      ? item.alias
      : item.alias
        ? [item.alias]
        : []
  return aliases.length ? aliases[0] : ''
}

/**
 * 按需获取单首歌曲的详细音质信息，并补充到现有信息中
 */
const fetchAndApplyDetailedQuality = async(musicInfo, retryNum = 0) => {
  let latestMusicInfo = null
  for (const list of allMusicList.values()) {
    const found = list.find(item => item.id === musicInfo.id)
    if (found) {
      console.log("found", found)
      latestMusicInfo = found
      break
    }
  }
  const currentMusicInfo = latestMusicInfo || musicInfo
  console.log("found -> currentMusicInfo", currentMusicInfo)
  if (currentMusicInfo.meta._full) return currentMusicInfo

  const songId = currentMusicInfo.meta.songId
  if (fetchingDetails.has(songId) && retryNum === 0) return currentMusicInfo
  if (retryNum === 0) fetchingDetails.add(songId)

  try {
    const requestObj = httpFetch(`https://music.163.com/api/song/music/detail/get?songId=${songId}`, {
      method: 'get',
      headers: {
        'User-Agent': 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
        origin: 'https://music.163.com',
      },
    })
    const { body, statusCode } = await requestObj.promise

    if (statusCode !== 200 || !body || body.code !== 200) {
      throw new Error('Failed to get song quality information from API')
    }

    const data = body.data

    const newTypes = [...musicInfo.meta.qualitys]
    const new_Types = { ...musicInfo.meta._qualitys }

    if (data.jm && data.jm.size && !new_Types.master) {
      const size = sizeFormate(data.jm.size)
      newTypes.push({ type: 'master', size })
      new_Types.master = { size }
    }
    if (data.db && data.db.size && !new_Types.atmos) {
      const size = sizeFormate(data.db.size)
      newTypes.push({ type: 'atmos', size })
      new_Types.atmos = { size }
    }

    const updatedMusicInfo = {
      ...musicInfo,
      meta: {
        ...musicInfo.meta,
        qualitys: newTypes,
        _qualitys: new_Types,
        _full: true, // 标记为已获取完整信息
      },
    }

    // 找到这首歌存在的所有列表ID
    const listIdsToUpdate = [];
    for (const [listId, list] of allMusicList.entries()) {
      if (list.some(item => item.id === musicInfo.id)) {
        listIdsToUpdate.push(listId);
      }
    }

    // 在所有包含这首歌的列表中更新它的信息
    if (listIdsToUpdate.length) {
      console.log('updateListMusics');
      void updateListMusics(listIdsToUpdate.map(id => ({ id, musicInfo: updatedMusicInfo })));
    } else {
      console.log('global.app_event.musicInfoUpdate');
      global.app_event.musicInfoUpdate(updatedMusicInfo);
    }

    // 如果当前播放的就是这首歌，也需要更新播放器内的状态
    if (playerState.playMusicInfo.musicInfo?.id === musicInfo.id) {
      console.log('updatePlayMusicInfo');
      playerState.playMusicInfo.musicInfo.meta = updatedMusicInfo.meta;
    }

    fetchingDetails.delete(songId)
    return updatedMusicInfo

  } catch (error) {
    if (++retryNum > 2) {
      console.error(`Failed to fetch details for ${musicInfo.name} after max retries:`, error)
      fetchingDetails.delete(songId)
      return { ...musicInfo, meta: { ...musicInfo.meta, _full: false } }
    }

    const delay = 200
    console.log(`Retrying fetch details for ${musicInfo.name} in ${delay}ms... (Attempt ${retryNum})`)
    await new Promise(resolve => setTimeout(resolve, delay))

    return fetchAndApplyDetailedQuality(musicInfo, retryNum)
  }
}

module.exports.default = {
  getSinger(singers) {
    let arr = []
    singers?.forEach((singer) => {
      arr.push(singer.name)
    })
    return arr.join('、')
  },
  async filterList({ songs, privileges }) {
    if (songs.length && songs[0].album && songs[0].duration != null) {
      // 将其转换为后续流程期望的格式 (ar, al, dt)
      songs = songs.map(item => ({
        id: item.id,
        name: item.name,
        alia: Array.isArray(item.alia)
          ? item.alia
          : Array.isArray(item.alias)
            ? item.alias
            : item.alias
              ? [item.alias]
              : [],
        ar: item.artists, // 将 artists 映射到 ar
        al: item.album,   // 将 album 映射到 al
        dt: item.duration, // 将 duration (毫秒) 映射到 dt
        publishTime: item.album?.publishTime,
        pc: item.pc, // 保留可能存在的 pc 字段
        fee: item.fee,
        originCoverType: item.originCoverType,
        noCopyrightRcmd: item.noCopyrightRcmd,
        mv: item.mv,
        l: item.lMusic,
        m: item.mMusic,
        h: item.hMusic,
        sq: item.sqMusic,
        hr: item.hrMusic
      }));
    }

    const list = []
    let qualityInfoMap = {}


    // --- 新增的逻辑判断 ---
    // 检查传入的歌曲对象是否已经自带了音质信息（h, m, l, sq等）
    if (songs.length && (songs[0].h || songs[0].m || songs[0].l || songs[0].sq)) {
      // 如果有，则直接从现有数据构建 qualityInfoMap，不再发起网络请求
      songs.forEach(item => {
        const types = []
        const _types = {}
        let size

        if (item.hr) {
          size = sizeFormate(item.hr.size)
          types.push({ type: 'hires', size })
          _types.hires = { size }
        }
        if (item.sq) {
          size = sizeFormate(item.sq.size)
          types.push({ type: 'flac', size })
          _types.flac = { size }
        }
        if (item.h) {
          size = sizeFormate(item.h.size)
          types.push({ type: '320k', size })
          _types['320k'] = { size }
        }
        if (item.m) {
          size = sizeFormate(item.m.size)
          types.push({ type: '128k', size })
          _types['128k'] = { size }
        }
        if (item.l) {
          size = sizeFormate(item.l.size)
          if (!_types['128k']) { // 有些歌曲可能只有l音质
            types.push({ type: '128k', size })
            _types['128k'] = { size }
          }
        }
        types.reverse()
        qualityInfoMap[item.id] = { types, _types }
      })
    } else {
      // --- 保留原有逻辑 ---
      // 如果没有自带音质信息，才去批量请求
      const idList = songs.map((item) => item.id)
      qualityInfoMap = await getBatchMusicQualityInfo(idList)
    }

    songs.forEach((item, index) => {
      const { types = [], _types = {} } = qualityInfoMap[item.id] || { types: [], _types: {} }

      if (item.pc) {
        list.push({
          id: 'wy_' + item.id,
          name: item.pc.sn ?? '',
          alias: getAlias(item),
          singer: item.pc.ar ?? '',
          source: 'wy',
          interval: formatPlayTime(item.dt / 1000),
          meta: {
            songId: item.id,
            fee: item.fee,
            albumName: item.pc.alb ?? '',
            albumId: item.al?.id,
            picUrl: item.al?.picUrl,
            qualitys: types,
            _qualitys: _types,
            noCopyrightRcmd: item.noCopyrightRcmd,
          },
          releaseDate: item.publishTime ? dateFormat(item.publishTime, 'Y-M-D') : null,
          songmid: item.id,
          img: item.al?.picUrl ?? '',
          lrc: null,
          otherSource: null,
          types,
          _types,
          typeUrl: {},
        })
      } else {
        list.push({
          id: 'wy_' + item.id,
          name: item.name ?? '',
          alias: getAlias(item),
          singer: this.getSinger(item.ar),
          artists: item.ar,
          albumName: item.al?.name,
          albumId: item.al?.id,
          source: 'wy',
          interval: formatPlayTime(item.dt / 1000),
          meta: {
            songId: item.id,
            fee: item.fee,
            albumName: item.al?.name,
            albumId: item.al?.id,
            picUrl: item.al?.picUrl,
            qualitys: types,
            _qualitys: _types,
            originCoverType: item.originCoverType,
            noCopyrightRcmd: item.noCopyrightRcmd,
            mv: item.mv,
          },
          releaseDate: item.publishTime ? dateFormat(item.publishTime, 'Y-M-D') : null,
          songmid: item.id,
          img: item.al?.picUrl,
          lrc: null,
          otherSource: null,
          types,
          _types,
          typeUrl: {},
        })
      }
    })
    return list
  },
  async getList(ids = [], retryNum = 0) {
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const requestObj = httpFetch('https://music.163.com/weapi/v3/song/detail', {
        method: 'post',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
          origin: 'https://music.163.com',
        },
        form: weapi({
          c: '[' + ids.map((id) => '{"id":' + id + '}').join(',') + ']',
          ids: '[' + ids.join(',') + ']',
        }),
      })
      const { body, statusCode } = await requestObj.promise
      if (statusCode != 200 || body.code !== 200) throw new Error('获取歌曲详情失败')
      return { source: 'wy', list: await this.filterList(body) }
    } catch (error) {
      console.log(`获取歌曲详情失败，正在进行第 ${retryNum + 1} 次重试...`, error.message)
      return this.getList(ids, retryNum + 1)
    }
  },
}


exports.fetchAndApplyDetailedQuality=fetchAndApplyDetailedQuality;
},
"utils/musicSdk/wy/quality_detail":function(module,exports){
const { httpFetch }=__require("utils/request");
const { dnsLookup }=__require("utils/musicSdk/utils");
const { headers, timeout }=__require("utils/musicSdk/options");
const { sizeFormate }=__require("utils/index");

const getMusicQualityInfo = (id) => {
  const requestObj = httpFetch(`https://music.163.com/api/song/music/detail/get?songId=${id}`, {
    method: 'get',
    timeout,
    headers,
    
    family: 4,
  })

  const types = []
  const _types = {}

  requestObj.promise = requestObj.promise.then(({ statusCode, body }) => {
    if (statusCode != 200 && body.code != 200) return Promise.reject(new Error('获取音质信息失败'))

    const data = body.data

    types.length = 0
    Object.keys(_types).forEach((key) => delete _types[key])

    if (data.l != null && data.l.size != null) {
      let size = sizeFormate(data.l.size)
      types.push({ type: '128k', size })
      _types['128k'] = { size }
    } else if (data.m != null && data.m.size != null) {
      let size = sizeFormate(data.m.size)
      types.push({ type: '128k', size })
      _types['128k'] = { size }
    }

    if (data.h != null && data.h.size != null) {
      let size = sizeFormate(data.h.size)
      types.push({ type: '320k', size })
      _types['320k'] = { size }
    }

    if (data.sq != null && data.sq.size != null) {
      let size = sizeFormate(data.sq.size)
      types.push({ type: 'flac', size })
      _types.flac = { size }
    }

    if (data.hr != null && data.hr.size != null) {
      let size = sizeFormate(data.hr.size)
      types.push({ type: 'hires', size })
      _types.hires = { size }
    }

    if (data.jm != null && data.jm.size != null) {
      let size = sizeFormate(data.jm.size)
      types.push({ type: 'master', size })
      _types.master = { size }
    }

    if (data.je != null && data.je.size != null) {
      let size = sizeFormate(data.je.size)
      types.push({ type: 'atmos', size })
      _types.atmos = { size }
    }

    return { types: [...types], _types: { ..._types } }
  })

  return { requestObj, types, _types }
}

const getBatchMusicQualityInfo = async (idList) => {
  const ids = idList.filter((id) => id)

  const qualityPromises = ids.map((id) => {
    const result = getMusicQualityInfo(id)
    return result.requestObj.promise.catch((err) => {
      console.error(`获取歌曲 ${id} 音质信息失败:`, err)
      return { types: [], _types: {} }
    })
  })

  const qualityResults = await Promise.all(qualityPromises)

  const qualityInfoMap = {}
  ids.forEach((id, index) => {
    qualityInfoMap[id] = qualityResults[index] || { types: [], _types: {} }
  })

  return qualityInfoMap
}


exports.getMusicQualityInfo=getMusicQualityInfo;
exports.getBatchMusicQualityInfo=getBatchMusicQualityInfo;
},
"utils/musicSdk/mg/musicSearch":function(module,exports){
const { httpFetch }=__require("utils/request");
const { sizeFormate, formatPlayTime }=__require("utils/index");
const { toMD5, formatSingerName }=__require("utils/musicSdk/utils");

const createSignature = (time, str) => {
  const deviceId = '963B7AA0D21511ED807EE5846EC87D20'
  const signatureMd5 = '6cdc72a439cef99a3418d2a78aa28c73'
  const sign = toMD5(
    `${str}${signatureMd5}yyapp2d16148780a1dcc7408e06336b98cfd50${deviceId}${time}`
  )
  return { sign, deviceId }
}

module.exports.default = {
  limit: 20,
  total: 0,
  page: 0,
  allPage: 1,

  // 旧版API
  // musicSearch(str, page, limit) {
  //   const searchRequest = httpFetch(`http://pd.musicapp.migu.cn/MIGUM2.0/v1.0/content/search_all.do?ua=Android_migu&version=5.0.1&text=${encodeURIComponent(str)}&pageNo=${page}&pageSize=${limit}&searchSwitch=%7B%22song%22%3A1%2C%22album%22%3A0%2C%22singer%22%3A0%2C%22tagSong%22%3A0%2C%22mvSong%22%3A0%2C%22songlist%22%3A0%2C%22bestShow%22%3A1%7D`, {
  // searchRequest = httpFetch(`http://pd.musicapp.migu.cn/MIGUM2.0/v1.0/content/search_all.do?ua=Android_migu&version=5.0.1&text=${encodeURIComponent(str)}&pageNo=${page}&pageSize=${limit}&searchSwitch=%7B%22song%22%3A1%2C%22album%22%3A0%2C%22singer%22%3A0%2C%22tagSong%22%3A0%2C%22mvSong%22%3A0%2C%22songlist%22%3A0%2C%22bestShow%22%3A1%7D`, {
  // searchRequest = httpFetch(`http://jadeite.migu.cn:7090/music_search/v2/search/searchAll?sid=4f87090d01c84984a11976b828e2b02c18946be88a6b4c47bcdc92fbd40762db&isCorrect=1&isCopyright=1&searchSwitch=%7B%22song%22%3A1%2C%22album%22%3A0%2C%22singer%22%3A0%2C%22tagSong%22%3A1%2C%22mvSong%22%3A0%2C%22bestShow%22%3A1%2C%22songlist%22%3A0%2C%22lyricSong%22%3A0%7D&pageSize=${limit}&text=${encodeURIComponent(str)}&pageNo=${page}&sort=0`, {
  // searchRequest = httpFetch(`https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/search_all.do?isCopyright=1&isCorrect=1&pageNo=${page}&pageSize=${limit}&searchSwitch={%22song%22:1,%22album%22:0,%22singer%22:0,%22tagSong%22:0,%22mvSong%22:0,%22songlist%22:0,%22bestShow%22:0}&sort=0&text=${encodeURIComponent(str)}`)
  //   // searchRequest = httpFetch(`http://jadeite.migu.cn:7090/music_search/v2/search/searchAll?sid=4f87090d01c84984a11976b828e2b02c18946be88a6b4c47bcdc92fbd40762db&isCorrect=1&isCopyright=1&searchSwitch=%7B%22song%22%3A1%2C%22album%22%3A0%2C%22singer%22%3A0%2C%22tagSong%22%3A1%2C%22mvSong%22%3A0%2C%22bestShow%22%3A1%2C%22songlist%22%3A0%2C%22lyricSong%22%3A0%7D&pageSize=${limit}&text=${encodeURIComponent(str)}&pageNo=${page}&sort=0`, {
  //     headers: {
  //       // sign: 'c3b7ae985e2206e97f1b2de8f88691e2',
  //       // timestamp: 1578225871982,
  //       // appId: 'yyapp2',
  //       // mode: 'android',
  //       // ua: 'Android_migu',
  //       // version: '6.9.4',
  //       osVersion: 'android 7.0',
  //       'User-Agent': 'okhttp/3.9.1',
  //     },
  //   })
  //   // searchRequest = httpFetch(`https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/search_all.do?isCopyright=1&isCorrect=1&pageNo=${page}&pageSize=${limit}&searchSwitch={%22song%22:1,%22album%22:0,%22singer%22:0,%22tagSong%22:0,%22mvSong%22:0,%22songlist%22:0,%22bestShow%22:0}&sort=0&text=${encodeURIComponent(str)}`)
  //   return searchRequest.promise.then(({ body }) => body)
  // },
  // handleResult(rawData) {
  //   // console.log(rawData)
  //   let ids = new Set()
  //   const list = []
  //   rawData.forEach(item => {
  //     if (ids.has(item.id)) return
  //     ids.add(item.id)
  //     const types = []
  //     const _types = {}
  //     item.newRateFormats && item.newRateFormats.forEach(type => {
  //       let size
  //       switch (type.formatType) {
  //         case 'PQ':
  //           size = sizeFormate(type.size ?? type.androidSize)
  //           types.push({ type: '128k', size })
  //           _types['128k'] = {
  //             size,
  //           }
  //           break
  //         case 'HQ':
  //           size = sizeFormate(type.size ?? type.androidSize)
  //           types.push({ type: '320k', size })
  //           _types['320k'] = {
  //             size,
  //           }
  //           break
  //         case 'SQ':
  //           size = sizeFormate(type.size ?? type.androidSize)
  //           types.push({ type: 'flac', size })
  //           _types.flac = {
  //             size,
  //           }
  //           break
  //         case 'ZQ':
  //           size = sizeFormate(type.size ?? type.androidSize)
  //           types.push({ type: 'hires', size })
  //           _types.hires = {
  //             size,
  //           }
  //           break
  //       }
  //     })

  //     const albumNInfo = item.albums && item.albums.length
  //       ? {
  //           id: item.albums[0].id,
  //           name: item.albums[0].name,
  //         }
  //       : {}

  //     list.push({
  //       singer: this.getSinger(item.singers),
  //       name: item.name,
  //       albumName: albumNInfo.name,
  //       albumId: albumNInfo.id,
  //       songmid: item.songId,
  //       copyrightId: item.copyrightId,
  //       source: 'mg',
  //       interval: null,
  //       img: item.imgItems && item.imgItems.length ? item.imgItems[0].img : null,
  //       lrc: null,
  //       lrcUrl: item.lyricUrl,
  //       mrcUrl: item.mrcurl,
  //       trcUrl: item.trcUrl,
  //       otherSource: null,
  //       types,
  //       _types,
  //       typeUrl: {},
  //     })
  //   })
  //   return list
  // },

  legacyMusicSearch(str, page, limit) {
    const time = Date.now().toString()
    const signData = createSignature(time, str)
    const searchRequest = httpFetch(
      `https://jadeite.migu.cn/music_search/v3/search/searchAll?isCorrect=0&isCopyright=1&searchSwitch=%7B%22song%22%3A1%2C%22album%22%3A0%2C%22singer%22%3A0%2C%22tagSong%22%3A1%2C%22mvSong%22%3A0%2C%22bestShow%22%3A1%2C%22songlist%22%3A0%2C%22lyricSong%22%3A0%7D&pageSize=${limit}&text=${encodeURIComponent(str)}&pageNo=${page}&sort=0&sid=USS`,
      {
        headers: {
          uiVersion: 'A_music_3.6.1',
          deviceId: signData.deviceId,
          timestamp: time,
          sign: signData.sign,
          channel: '0146921',
          'User-Agent':
            'Mozilla/5.0 (Linux; U; Android 11.0.0; zh-cn; MI 11 Build/OPR1.170623.032) AppleWebKit/534.30 (KHTML, like Gecko) Version/4.0 Mobile Safari/534.30',
        },
      }
    )
    return searchRequest.promise.then(({ body, statusCode }) => {
      if (statusCode !== 200) throw new Error('咪咕搜索请求失败（HTTP ' + statusCode + '）')
      return body
    })
  },
  async webMusicSearch(str, page, limit) {
    const request = httpFetch(
      `https://app.u.nf.migu.cn/pc/resource/song/item/search/v1.0?text=${encodeURIComponent(str)}&pageNo=${page}&pageSize=${limit}`,
      { accountCookie: false, timeout: 8000 }
    )
    let response
    try {
      response = await request.promise
    } catch (error) {
      // No extra request on cancellation, access denial or rate limiting.
      if (/取消|abort|cancel|限流|\b(?:401|403|429)\b/i.test(String(error))) throw error
      return null
    }
    const { body, statusCode } = response
    if (statusCode === 408 || statusCode >= 500) return null
    if (statusCode !== 200) throw new Error('咪咕搜索请求失败（HTTP ' + statusCode + '）')
    if (Array.isArray(body)) return body
    // A business rejection is not a transport failure and must remain visible.
    if (body?.code != null && !['000000', '0', '200'].includes(String(body.code)))
      throw new Error('咪咕搜索暂未返回可用结果' + (/^\d{1,6}$/.test(String(body.code)) ? '（状态 ' + body.code + '）' : ''))
    const list = body?.songList ?? body?.data?.songList
    return Array.isArray(list) ? list : null
  },
  filterData(rawData) {
    // console.log(rawData)
    const list = []
    const ids = new Set()

    rawData.forEach((item) => {
      (Array.isArray(item) ? item : [item]).forEach((data) => {
        const name = data?.songName ?? data?.name
        if (!data?.songId || !data.copyrightId || !name || ids.has(String(data.copyrightId))) return
        ids.add(String(data.copyrightId))

        const types = []
        const _types = {}
        if (Array.isArray(data.audioFormats))
          data.audioFormats.filter(Boolean).forEach((type) => {
            let size
            switch (type.formatType) {
              case 'PQ':
                size = sizeFormate(type.asize ?? type.isize)
                types.push({ type: '128k', size })
                _types['128k'] = {
                  size,
                }
                break
              case 'HQ':
                size = sizeFormate(type.asize ?? type.isize)
                types.push({ type: '320k', size })
                _types['320k'] = {
                  size,
                }
                break
              case 'SQ':
                size = sizeFormate(type.asize ?? type.isize)
                types.push({ type: 'flac', size })
                _types.flac = {
                  size,
                }
                break
              case 'ZQ24':
                size = sizeFormate(type.asize ?? type.isize)
                types.push({ type: 'hires', size })
                _types.hires = {
                  size,
                }
                break
            }
          })

        let img = data.img3 || data.img2 || data.img1 || null
        if (typeof img !== 'string') img = null
        else if (img.startsWith('//')) img = 'https:' + img
        else if (img.startsWith('/')) img = 'https://d.musicapp.migu.cn' + img

        list.push({
          singer: formatSingerName(Array.isArray(data.singerList) ? data.singerList.filter(Boolean) : []),
          name,
          albumName: data.album,
          albumId: data.albumId,
          songmid: data.songId,
          copyrightId: data.copyrightId,
          contentId: data.contentId,
          source: 'mg',
          interval: formatPlayTime(data.duration),
          img,
          lrc: null,
          lrcUrl: data.lrcUrl,
          mrcUrl: data.mrcurl,
          trcUrl: data.trcUrl,
          types,
          _types,
          typeUrl: {},
        })
      })
    })
    return list
  },
  async search(str, page = 1, limit = this.limit) {
    // The web catalog caps pages at 20. Use the same page size for the legacy fallback.
    const pageSize = Math.min(20, Math.max(1, Number(limit) || 20))
    let raw = await this.webMusicSearch(str, page, pageSize)
    let totalCount = null
    if (raw === null) {
      const result = await this.legacyMusicSearch(str, page, pageSize)
      if (!result || !['000000', '0'].includes(String(result.code))) {
        const status = /^\d{1,6}$/.test(String(result?.code)) ? '（状态 ' + result.code + '）' : ''
        throw new Error('咪咕搜索暂未返回可用结果' + status)
      }
      const data = result.songResultData
      raw = data?.resultList ?? data?.result
      if (!Array.isArray(raw)) {
        if (data?.totalCount === 0 || data?.totalCount === '0') raw = []
        else throw new Error('咪咕搜索返回了无法识别的数据')
      }
      if (data.totalCount != null && Number.isFinite(Number(data.totalCount)))
        totalCount = Number(data.totalCount)
    }
    const list = this.filterData(raw)
    if (raw.length && !list.length) throw new Error('咪咕搜索返回了无法识别的数据')
    // The web response provides no total count, so a full page may have a successor.
    const allPage = totalCount === null ? page + Number(raw.length >= pageSize)
      : Math.max(page, Math.ceil(totalCount / pageSize))
    return { list, allPage, limit: pageSize, total: totalCount ?? ((page - 1) * pageSize + list.length), source: 'mg' }
  },
}


exports.createSignature=createSignature;
},
"utils/musicSdk/wy/lyric":function(module,exports){
const { httpFetch }=__require("utils/request");
const { eapi }=__require("utils/musicSdk/wy/utils/crypto");
// import { decodeName } from '../..'

// const parseLyric = (str, lrc) => {
//   if (!str) return ''

//   str = str.replace(/\r/g, '')

//   let lxlyric = str.replace(/\[((\d+),\d+)\].*/g, str => {
//     let result = str.match(/\[((\d+),\d+)\].*/)
//     let time = parseInt(result[2])
//     let ms = time % 1000
//     time /= 1000
//     let m = parseInt(time / 60).toString().padStart(2, '0')
//     time %= 60
//     let s = parseInt(time).toString().padStart(2, '0')
//     time = `${m}:${s}.${ms}`
//     str = str.replace(result[1], time)

//     let startTime = 0
//     str = str.replace(/\(0,1\) /g, ' ').replace(/\(\d+,\d+\)/g, time => {
//       const [start, end] = time.replace(/^\((\d+,\d+)\)$/, '$1').split(',')

//       time = `<${parseInt(startTime + parseInt(start))},${end}>`
//       startTime = parseInt(startTime + parseInt(end))
//       return time
//     })

//     return str
//   })

//   lxlyric = decodeName(lxlyric)
//   return lxlyric.trim()
// }

const eapiRequest = (url, data) => {
  return httpFetch('https://interface3.music.163.com/eapi/song/lyric/v1', {
    method: 'post',
    headers: {
      'User-Agent':
        'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
      origin: 'https://music.163.com',
      // cookie: '',
    },
    form: eapi(url, data),
  })
  // requestObj.promise = requestObj.promise.then(({ body }) => {
  //   // console.log(raw)
  //   console.log(body)
  //   // console.log(eapiDecrypt(raw))
  //   // return eapiDecrypt(raw)
  //   return body
  // })
  // return requestObj
}

const parseTools = {
  rxps: {
    info: /^{"/,
    lineTime: /^\[(\d+),\d+\]/,
    wordTime: /\(\d+,\d+,\d+\)/,
    wordTimeAll: /(\(\d+,\d+,\d+\))/g,
  },
  msFormat(timeMs) {
    if (Number.isNaN(timeMs)) return ''
    let ms = timeMs % 1000
    timeMs /= 1000
    let m = parseInt(timeMs / 60)
      .toString()
      .padStart(2, '0')
    timeMs %= 60
    let s = parseInt(timeMs).toString().padStart(2, '0')
    return `[${m}:${s}.${ms}]`
  },
  parseLyric(lines) {
    const lxlrcLines = []
    const lrcLines = []

    for (let line of lines) {
      line = line.trim()
      let result = this.rxps.lineTime.exec(line)
      if (!result) {
        if (line.startsWith('[offset')) {
          lxlrcLines.push(line)
          lrcLines.push(line)
        }
        continue
      }

      const startMsTime = parseInt(result[1])
      const startTimeStr = this.msFormat(startMsTime)
      if (!startTimeStr) continue

      let words = line.replace(this.rxps.lineTime, '')

      lrcLines.push(`${startTimeStr}${words.replace(this.rxps.wordTimeAll, '')}`)

      let times = words.match(this.rxps.wordTimeAll)
      if (!times) continue
      times = times.map((time) => {
        const result = /\((\d+),(\d+),\d+\)/.exec(time)
        return `<${Math.max(parseInt(result[1]) - startMsTime, 0)},${result[2]}>`
      })
      const wordArr = words.split(this.rxps.wordTime)
      wordArr.shift()
      const newWords = times.map((time, index) => `${time}${wordArr[index]}`).join('')
      lxlrcLines.push(`${startTimeStr}${newWords}`)
    }
    return {
      lyric: lrcLines.join('\n'),
      lxlyric: lxlrcLines.join('\n'),
    }
  },
  parseHeaderInfo(str) {
    str = str.trim()
    str = str.replace(/\r/g, '')
    if (!str) return null
    const lines = str.split('\n')
    return lines.map((line) => {
      if (!this.rxps.info.test(line)) return line
      try {
        const info = JSON.parse(line)
        const timeTag = this.msFormat(info.t)
        return timeTag ? `${timeTag}${info.c.map((t) => t.tx).join('')}` : ''
      } catch {
        return ''
      }
    })
  },
  getIntv(interval) {
    if (!interval) return 0
    if (!interval.includes('.')) interval += '.0'
    let arr = interval.split(/:|\./)
    while (arr.length < 3) arr.unshift('0')
    const [m, s, ms] = arr
    return parseInt(m) * 3600000 + parseInt(s) * 1000 + parseInt(ms)
  },
  fixTimeTag(lrc, targetlrc) {
    let lrcLines = lrc.split('\n')
    const targetlrcLines = targetlrc.split('\n')
    const timeRxp = /^\[([\d:.]+)\]/
    let temp = []
    let newLrc = []
    targetlrcLines.forEach((line) => {
      const result = timeRxp.exec(line)
      if (!result) return
      const words = line.replace(timeRxp, '')
      if (!words.trim()) return
      const t1 = this.getIntv(result[1])

      while (lrcLines.length) {
        const lrcLine = lrcLines.shift()
        const lrcLineResult = timeRxp.exec(lrcLine)
        if (!lrcLineResult) continue
        const t2 = this.getIntv(lrcLineResult[1])
        if (Math.abs(t1 - t2) < 100) {
          const lrc = line.replace(timeRxp, lrcLineResult[0]).trim()
          if (!lrc) continue
          newLrc.push(lrc)
          break
        }
        temp.push(lrcLine)
      }
      lrcLines = [...temp, ...lrcLines]
      temp = []
    })
    return newLrc.join('\n')
  },
  parse(ylrc, ytlrc, yrlrc, lrc, tlrc, rlrc) {
    const info = {
      lyric: '',
      tlyric: '',
      rlyric: '',
      lxlyric: '',
    }
    if (ylrc) {
      let lines = this.parseHeaderInfo(ylrc)
      if (lines) {
        const result = this.parseLyric(lines)
        if (ytlrc) {
          const lines = this.parseHeaderInfo(ytlrc)
          if (lines) {
            // if (lines.length == result.lyricLines.length) {
            info.tlyric = this.fixTimeTag(result.lyric, lines.join('\n'))
            // } else info.tlyric = lines.join('\n')
          }
        }
        if (yrlrc) {
          const lines = this.parseHeaderInfo(yrlrc)
          if (lines) {
            // if (lines.length == result.lyricLines.length) {
            info.rlyric = this.fixTimeTag(result.lyric, lines.join('\n'))
            // } else info.rlyric = lines.join('\n')
          }
        }

        const timeRxp = /^\[[\d:.]+\]/
        const headers = lines.filter((l) => timeRxp.test(l)).join('\n')
        info.lyric = `${headers}\n${result.lyric}`
        info.lxlyric = result.lxlyric
        return info
      }
    }
    if (lrc) {
      const lines = this.parseHeaderInfo(lrc)
      if (lines) info.lyric = lines.join('\n')
    }
    if (tlrc) {
      const lines = this.parseHeaderInfo(tlrc)
      if (lines) info.tlyric = lines.join('\n')
    }
    if (rlrc) {
      const lines = this.parseHeaderInfo(rlrc)
      if (lines) info.rlyric = lines.join('\n')
    }

    return info
  },
}

// https://github.com/Binaryify/NeteaseCloudMusicApi/pull/1523/files
// export default songmid => {
//   const requestObj = httpFetch('https://music.163.com/api/linux/forward', {
//     method: 'post',
//     'User-Agent': 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36',
//     form: linuxapi({
//       method: 'POST',
//       url: 'https://music.163.com/api/song/lyric?_nmclfl=1',
//       params: {
//         id: songmid,
//         tv: -1,
//         lv: -1,
//         rv: -1,
//         kv: -1,
//       },
//     }),
//   })
//   requestObj.promise = requestObj.promise.then(({ body }) => {
//     if (body.code !== 200 || !body?.lrc?.lyric) return Promise.reject(new Error('Get lyric failed'))
//     // console.log(body)
//     return {
//       lyric: body.lrc.lyric,
//       tlyric: body.tlyric?.lyric ?? '',
//       rlyric: body.romalrc?.lyric ?? '',
//       // lxlyric: parseLyric(body.klyric.lyric),
//     }
//   })
//   return requestObj
// }

// https://github.com/lyswhut/lx-music-mobile/issues/370
const fixTimeLabel = (lrc, tlrc, romalrc) => {
  if (lrc) {
    let newLrc = lrc.replace(/\[(\d{2}:\d{2}):(\d{2})]/g, '[$1.$2]')
    let newTlrc = tlrc?.replace(/\[(\d{2}:\d{2}):(\d{2})]/g, '[$1.$2]') ?? tlrc
    if (newLrc != lrc || newTlrc != tlrc) {
      lrc = newLrc
      tlrc = newTlrc
      if (romalrc)
        romalrc = romalrc
          .replace(/\[(\d{2}:\d{2}):(\d{2,3})]/g, '[$1.$2]')
          .replace(/\[(\d{2}:\d{2}\.\d{2})0]/g, '[$1]')
    }
  }

  return { lrc, tlrc, romalrc }
}

// https://github.com/Binaryify/NeteaseCloudMusicApi/blob/master/module/lyric_new.js
const getLyricWithRetry = (songmid, retryNum = 0) => {
  const requestObj = eapiRequest('/api/song/lyric/v1', {
    id: songmid,
    cp: false,
    tv: 0,
    lv: 0,
    rv: 0,
    kv: 0,
    yv: 0,
    ytv: 0,
    yrv: 0,
  })

  const promise = new Promise((resolve, reject) => {
    const attempt = (num) => {
      requestObj.promise.then(({ body, statusCode }) => {
        if (statusCode !== 200 || body.code !== 200) {
          throw new Error('获取歌词响应码无效');
        }

        if (body?.lrc?.lyric) {
          const fixTimeLabelLrc = fixTimeLabel(body.lrc.lyric, body.tlyric?.lyric, body.romalrc?.lyric);
          const info = parseTools.parse(
            body.yrc?.lyric,
            body.ytlrc?.lyric,
            body.yromalrc?.lyric,
            fixTimeLabelLrc.lrc,
            fixTimeLabelLrc.tlrc,
            fixTimeLabelLrc.romalrc,
          );
          resolve(info);
        } else {
          resolve({ lyric: '', tlyric: '', rlyric: '', lxlyric: '' });
        }
      }).catch(error => {
        if (num >= 2) {
          console.error(`获取歌词失败 (已达最大重试次数): ${songmid}`, error);
          reject(new Error('Get lyric failed'));
        } else {
          console.log(`获取歌词失败，将在200ms后进行第 ${num + 2} 次重试...`);
          setTimeout(() => {
            const nextRequest = eapiRequest('/api/song/lyric/v1', { id: songmid, cp: false, tv: 0, lv: 0, rv: 0, kv: 0, yv: 0, ytv: 0, yrv: 0 });
            requestObj.promise = nextRequest.promise;
            requestObj.cancelHttp = nextRequest.cancelHttp;
            attempt(num + 1);
          }, 200);
        }
      });
    };

    attempt(0);
  });

  return {
    promise,
    cancelHttp: requestObj.cancelHttp,
  }
}

module.exports.default = (songmid) => {
  return getLyricWithRetry(songmid)
}


},
"utils/musicSdk/tx/lyric":function(module,exports){
const { httpFetch }=__require("utils/request");
const { b64DecodeUnicode, decodeName }=__require("utils/index");

module.exports.default = {
  regexps: {
    matchLrc: /.+"lyric":"([\w=+/]*)".+/,
  },
  getLyric(songmid) {
    const requestObj = httpFetch(
      `https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${songmid}&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq`,
      {
        headers: {
          Referer: 'https://y.qq.com/portal/player.html',
        },
      }
    )
    requestObj.promise = requestObj.promise.then(({ body }) => {
      if (body.code != 0 || !body.lyric) return Promise.reject(new Error('Get lyric failed'))
      return {
        lyric: decodeName(b64DecodeUnicode(body.lyric)),
        tlyric: decodeName(b64DecodeUnicode(body.trans)),
      }
    })
    return requestObj
  },
}


},
"utils/musicSdk/wy/user":function(module,exports){
const { httpFetch }=__require("utils/request");
const { weapi }=__require("utils/musicSdk/wy/utils/crypto");
const { getWyUidCache, saveWyUidCache }=__require("utils/data");
const { toast, toMD5 }=__require("utils/tools");
const settingState=__default(__require("store/setting/state"));
const { setWyVipType }=__require("store/user/action");

module.exports.default = {
  async getUid(cookie, retryNum = 0) {
    if (!cookie) throw new Error('Cookie is required to get UID');
    const maxRetries = 3;
    const retryDelay = 200;

    try {
      const hashedCookie = toMD5(cookie);
      const cachedData = await getWyUidCache(hashedCookie);
      if (cachedData) {
        setWyVipType(cachedData.vipType);
        return cachedData.uid;
      }

      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const request = httpFetch('https://music.163.com/weapi/nuser/account/get', {
        method: 'post',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          csrf_token: csrfToken || '',
        }),
      });
      const { body, statusCode } = await request.promise;

      if (statusCode !== 200 || body.code !== 200) throw new Error('获取UID失败');
      if (!body.account) {
        toast('登录已过期或Cookie无效', 'long');
        throw new Error('登录已过期或Cookie无效');
      }

      const uid = body.account.id;
      setWyVipType(body.account.vipType);
      await saveWyUidCache(hashedCookie, String(uid), body.account.vipType);
      return uid;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.getUid(cookie, retryNum + 1);
      } else {
        console.error('获取UID失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async likeSong(songId, like, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    const cookie = settingState.setting['common.wy_cookie'];
    if (!cookie) return Promise.reject(new Error('未设置Cookie'));

    const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
    const data = {
      trackId: songId,
      like,
      time: 3,
      alg: 'itembased',
      csrf_token: csrfToken || '',
    };

    const requestObj = httpFetch('https://music.163.com/weapi/song/like', {
      method: 'post',
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie,
      },
      form: weapi(data),
    });

    try {
      const { body, statusCode } = await requestObj.promise;
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '操作失败');
      }
      return body;
    } catch (error) {
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.likeSong(songId, like, retryNum + 1);
      } else {
        throw error;
      }
    }
  },

  async getLikedSongList(uid, cookie, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;

    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const request = httpFetch('https://music.163.com/weapi/song/like/get', {
        method: 'post',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          uid: String(uid), // 确保uid是字符串
          csrf_token: csrfToken || '',
        }),
      });
      const { body, statusCode } = await request.promise;
      if (statusCode !== 200 || body.code !== 200) throw new Error('获取喜欢列表歌曲失败');
      return body.ids || [];
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.getLikedSongList(uid, cookie, retryNum + 1);
      } else {
        console.error('获取喜欢列表歌曲失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async getUserPlaylists(uid, cookie, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const requestObj = httpFetch('https://music.163.com/weapi/user/playlist', {
        method: 'post',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: `https://music.163.com/user/home?id=${uid}`,
          cookie,
        },
        form: weapi({
          uid,
          limit: 1000,
          offset: 0,
          includeVideo: true,
          csrf_token: csrfToken || '',
        }),
      });
      const { body } = await requestObj.promise;
      if (body.code !== 200) throw new Error('获取用户歌单失败');
      return body.playlist;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.getUserPlaylists(uid, cookie, retryNum + 1);
      } else {
        console.error('获取用户歌单失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async createPlaylist(name, privacy = '10', retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const data = {
        name,
        privacy, // 0 普通歌单,默认 10 隐私歌单
        type: 'NORMAL',
      };
      const cookie = settingState.setting['common.wy_cookie'];
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const { body } = await httpFetch('https://music.163.com/weapi/playlist/create', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({ ...data, csrf_token: csrfToken || '' }),
      }).promise;
      if (body.code !== 200) throw new Error(body.message || '创建歌单失败');
      return body.playlist;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.createPlaylist(name, privacy, retryNum + 1);
      } else {
        console.error('创建歌单失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async deletePlaylist(id, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const data = {
        ids: '[' + id + ']',
      };
      const cookie = settingState.setting['common.wy_cookie'];
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const { body } = await httpFetch('https://music.163.com/weapi/playlist/remove', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({ ...data, csrf_token: csrfToken || '' }),
      }).promise;
      if (body.code !== 200) throw new Error(body.message || '删除歌单失败');
      return body;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.deletePlaylist(id, retryNum + 1);
      } else {
        console.error('删除歌单失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async updatePlaylist(id, name, desc = '', retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const data = {
        '/api/playlist/desc/update': `{"id":${id},"desc":"${desc}"}`,
        '/api/playlist/update/name': `{"id":${id},"name":"${name}"}`,
      };
      const cookie = settingState.setting['common.wy_cookie'];
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
      const { body } = await httpFetch('https://music.163.com/weapi/batch', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({ ...data, csrf_token: csrfToken || '' }),
      }).promise;
      if (body.code !== 200) throw new Error(body.message || '编辑歌单失败');
      return body;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.updatePlaylist(id, name, desc, retryNum + 1);
      } else {
        console.error('编辑歌单失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async manipulatePlaylistTracks(op, pid, tracks, retryNum = 0) {
    const maxRetries = 3
    const retryDelay = 200

    const trackIds = Array.isArray(tracks) ? tracks.map(String) : [String(tracks)]
    const data = {
      op, // 'add' or 'del'
      pid,
      trackIds: JSON.stringify(trackIds),
      imme: 'true',
    }
    const cookie = settingState.setting['common.wy_cookie']

    const doRequest = (requestData) => {
      return httpFetch('https://music.163.com/weapi/playlist/manipulate/tracks', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi(requestData),
      }).promise
    }

    try {
      const { body } = await doRequest(data).catch(error => {
        // 网易云返回512代码时，表示歌曲已存在，此时重发一次请求（将歌曲id发两次）可以解决这个问题
        if (error.body && error.body.code === 512) {
          const doubleTrackIdsData = { ...data, trackIds: JSON.stringify([...trackIds, ...trackIds]) }
          return doRequest(doubleTrackIdsData)
        }
        throw error
      })

      if (body.code !== 200 && body.code !== 201) throw new Error(body.message || '操作失败')
      return body
    } catch (error) {
      console.error(`歌曲操作失败 (尝试 ${retryNum + 1}/${maxRetries}):`, error)
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay))
        return this.manipulatePlaylistTracks(op, pid, tracks, retryNum + 1)
      } else {
        console.error('歌曲操作失败 (已达最大重试次数)', error)
        throw error
      }
    }
  },

  /**
   * 获取关注的歌手列表
   * @param {number} limit
   * @param {number} offset
   */
  async getSublist(limit = 100, offset = 0, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const requestObj = httpFetch('https://music.163.com/weapi/artist/sublist', {
        method: 'post',
        form: weapi({
          limit,
          offset,
          total: true,
        }),
      });
      const { body } = await requestObj.promise;
      if (body.code !== 200) throw new Error('获取关注歌手列表失败');
      return body.data;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.getSublist(limit, offset, retryNum + 1);
      } else {
        console.error('获取关注歌手列表失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  async getSubAlbumList(limit = 100, offset = 0, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    try {
      const requestObj = httpFetch('https://music.163.com/weapi/album/sublist', {
        method: 'post',
        form: weapi({
          limit,
          offset,
          total: true,
        }),
      });
      const { body } = await requestObj.promise;
      if (body.code !== 200) throw new Error('获取收藏专辑列表失败');
      return body.data;
    } catch (error) {
      if (retryNum < maxRetries) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.getSubAlbumList(limit, offset, retryNum + 1);
      } else {
        console.error('获取收藏专辑列表失败 (重试次数已达上限)', error);
        throw error;
      }
    }
  },

  /**
   * 获取所有关注的歌手（自动分页）
   */
  async getAllSublist() {
    let allArtists = [];
    let offset = 0;
    const limit = 100;
    while (true) {
      const artists = await this.getSublist(limit, offset);
      allArtists = allArtists.concat(artists);
      if (artists.length < limit) break;
      offset += limit;
    }
    return allArtists;
  },

  /**
   * 获取所有收藏的专辑（自动分页）
   */
  async getAllSubAlbumList() {
    let allAlbums = [];
    let offset = 0;
    const limit = 100;
    while (true) {
      const albums = await this.getSubAlbumList(limit, offset);
      allAlbums = allAlbums.concat(albums);
      if (albums.length < limit) break;
      offset += limit;
    }
    return allAlbums;
  },

  /**
   * 关注/取消关注歌手
   * @param {string} id 歌手ID
   * @param {boolean} isFollow true为关注, false为取消关注
   */
  async followSinger(id, isFollow, retryNum = 0) {
    const maxRetries = 3
    const retryDelay = 200
    const cookie = settingState.setting['common.wy_cookie']
    if (!cookie) return Promise.reject(new Error('未设置Cookie'))

    const action = isFollow ? 'sub' : 'unsub'
    const requestObj = httpFetch(`https://music.163.com/weapi/artist/${action}`, {
      method: 'post',
      headers: {
        'User-Agent':
          'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie,
      },
      form: weapi({
        artistId: id,
        artistIds: `['${id}']`,
      }),
    })

    try {
      const { body, statusCode } = await requestObj.promise
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '操作失败')
      }
      return body
    } catch (error) {
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay))
        return this.followSinger(id, isFollow, retryNum + 1)
      } else {
        throw error
      }
    }
  },

  async subAlbum(id, isSub, retryNum = 0) {
    const maxRetries = 3
    const retryDelay = 200
    const cookie = settingState.setting['common.wy_cookie'];
    if (!cookie) return Promise.reject(new Error('未设置Cookie'));

    const action = isSub ? 'sub' : 'unsub';
    const requestObj = httpFetch(`https://music.163.com/weapi/album/${action}`, {
      method: 'post',
      headers: {
        'User-Agent':
          'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie,
      },
      form: weapi({
        id,
      }),
    });

    try {
      const { body, statusCode } = await requestObj.promise;
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '操作失败');
      }
      return body;
    } catch (error) {
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.subAlbum(id, isSub, retryNum + 1);
      } else {
        throw error;
      }
    }
  },


  async subPlaylist(id, isSub, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 200;
    const cookie = settingState.setting['common.wy_cookie'];
    if (!cookie) return Promise.reject(new Error('未设置Cookie'));

    const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
    const action = isSub ? 'subscribe' : 'unsubscribe';
    const requestObj = httpFetch(`https://music.163.com/weapi/playlist/${action}`, {
      method: 'post',
      headers: {
        'User-Agent':
          'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie,
      },
      form: weapi({
        id,
        csrf_token: csrfToken || '',
      }),
    });

    try {
      const { body, statusCode } = await requestObj.promise;
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '操作失败');
      }
      return body;
    } catch (error) {
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.subPlaylist(id, isSub, retryNum + 1);
      } else {
        throw error;
      }
    }
  },

  async scrobble(songId, sourceId, duration, retryNum = 0) {
    const maxRetries = 3;
    const retryDelay = 500;

    const cookie = settingState.setting['common.wy_cookie'];
    if (!cookie) return Promise.reject(new Error('未设置Cookie'));
    const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1];
    const payload = {
      logs: JSON.stringify([{
        action: 'play',
        json: {
          id: songId,
          download: 0,
          type: 'song',
          sourceId: String(sourceId), // 歌单或专辑 id
          time: Math.floor(duration), // 播放时长（秒）
          end: 'playend',
          wifi: 0,
        },
      }]),
    }

    const requestObj = httpFetch('https://music.163.com/weapi/feedback/weblog', {
      method: 'post',
      headers: {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie,
      },
      form: weapi({
        ...payload,
        csrf_token: csrfToken || '',
      }),
    })

    try {
      const { body, statusCode } = await requestObj.promise;
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '歌曲打点失败');
      }
      console.log('歌曲打点成功:', songId);
      return body;
    } catch (error) {
      console.error(`歌曲打点失败 (尝试 ${retryNum + 1}/${maxRetries}):`, error);
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay));
        return this.scrobble(songId, sourceId, duration, retryNum + 1);
      } else {
        console.error('歌曲打点失败 (已达最大重试次数)', error);
        throw error;
      }
    }
  },
}


},
"utils/musicSdk/wy/api-cookie":function(module,exports){
const { httpFetch }=__require("utils/request");
const { weapi }=__require("utils/musicSdk/wy/utils/crypto");
const settingState=__default(__require("store/setting/state"));

const getSongId = songInfo => songInfo.songmid || songInfo.meta?.songId

const getNoCopyrightRcmdSongId = songInfo => {
  const noCopyrightRcmd = songInfo.noCopyrightRcmd || songInfo.meta?.noCopyrightRcmd
  if (!noCopyrightRcmd) return null

  return noCopyrightRcmd.songId || noCopyrightRcmd.id || noCopyrightRcmd.song?.id || null
}

const createFallbackSongInfo = (songInfo, songId) => ({
  ...songInfo,
  songmid: songId,
  meta: {
    ...songInfo.meta,
    songId,
    originalSongId: getSongId(songInfo),
  },
})

const getMusicUrl = (songInfo, type, retryNum = 0, noCopyrightFallbackUsed = false) => {
  if (retryNum > 2) {
    const requestObj = {}
    requestObj.promise = Promise.reject(new Error('try max num'))
    requestObj.cancelHttp = () => { }
    return requestObj
  }

  const songId = getSongId(songInfo)
  const targetPrefer = {
    level: 'standard', // standard, higher, exhigh, lossless, hires, jyeffect, jymaster
    encodeType: 'flac',
  }
  switch (type) {
    case '128k':
      targetPrefer.level = 'standard'
      break
    case '320k':
      targetPrefer.level = 'exhigh'
      break
    case 'flac':
      targetPrefer.level = 'lossless'
      targetPrefer.encodeType = 'aac'
      break
    case 'hires':
      targetPrefer.level = 'hires'
      targetPrefer.encodeType = 'flac'
      break
    case 'master':
      targetPrefer.level = 'jymaster'
      targetPrefer.encodeType = 'flac'
      break
    default:
      targetPrefer.level = 'exhigh'
      break
  }

  const cookie = settingState.setting['common.wy_cookie']
  const requestObj = httpFetch('https://music.163.com/weapi/song/enhance/player/url/v1', {
    method: 'post',
    headers: {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
      origin: 'https://music.163.com',
      Referer: 'https://music.163.com',
      cookie,
    },
    form: weapi({
      ids: `[${songId}]`,
      level: targetPrefer.level,
      encodeType: targetPrefer.encodeType,
      csrf_token: (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1] || '',
    }),
  })

  requestObj.promise = requestObj.promise.then(({ body, statusCode }) => {
    if (statusCode !== 200 || body.code !== 200) {
      throw new Error('Cookie request failed')
    }

    const data = body.data[0]
    if (!data.url) {
      const fallbackSongId = getNoCopyrightRcmdSongId(songInfo)
      console.log(`wy api-cookie no url for songId: ${songId}, noCopyrightRcmd songId: ${fallbackSongId || 'none'}`)
      if (
        fallbackSongId &&
        !noCopyrightFallbackUsed &&
        String(fallbackSongId) !== String(songId)
      ) {
        console.log(`wy api-cookie fallback to noCopyrightRcmd songId: ${songId} -> ${fallbackSongId}`)
        const newRequestObj = getMusicUrl(
          createFallbackSongInfo(songInfo, fallbackSongId),
          type,
          0,
          true
        )
        requestObj.cancelHttp = newRequestObj.cancelHttp
        return newRequestObj.promise
      }
      if (data.fee === 1 || data.fee === 4) {
        return Promise.reject(new Error('VIP 歌曲或无版权，无法通过 Cookie 获取'))
      }
      return Promise.reject(new Error('未能获取到播放链接'))
    }

    if (data.freeTrialInfo) throw new Error('账号仅提供试听片段，请确认歌曲播放权限')
    return { type, url: data.url, level: data.level }
  }).catch(err => {
    if (err.message.includes('VIP') || err.message.includes('未能获取') || err.message.includes('试听')) {
      throw err
    }

    console.log('wy api-cookie getMusicUrl error, retrying...', retryNum + 1)
    const newRequestObj = getMusicUrl(songInfo, type, retryNum + 1, noCopyrightFallbackUsed)
    requestObj.cancelHttp = newRequestObj.cancelHttp
    return newRequestObj.promise
  })

  return requestObj
}


exports.getMusicUrl=getMusicUrl;
exports.getCookie=()=>settingState.setting['common.wy_cookie'];
},
"utils/musicSdk/wy/songList":function(module,exports){
const { weapi, linuxapi }=__require("utils/musicSdk/wy/utils/crypto");
const { httpFetch }=__require("utils/request");
const { formatPlayTime, sizeFormate, dateFormat, formatPlayCount }=__require("utils/index");
const musicDetailApi=__default(__require("utils/musicSdk/wy/musicDetail"));
const { eapiRequest }=__require("utils/musicSdk/wy/utils/index");
const { formatSingerName }=__require("utils/musicSdk/utils");

module.exports.default = {
  _requestObj_tags: null,
  _requestObj_hotTags: null,
  _requestObj_list: null,
  limit_list: 30,
  limit_song: 100000,
  successCode: 200,
  cookie: 'MUSIC_U=',
  sortList: [
    {
      name: '最热',
      tid: 'hot',
      id: 'hot',
    },
  ],
  regExps: {
    listDetailLink: /^.+(?:\?|&)id=(\d+)(?:&.*$|#.*$|$)/,
    listDetailLink2: /^.+\/playlist\/(\d+)\/\d+\/.+$/,
  },

  async handleParseId(link, retryNum = 0) {
    if (retryNum > 2) throw new Error('link try max num')

    const requestObj_listDetailLink = httpFetch(link)
    const { url, statusCode } = await requestObj_listDetailLink.promise
    // console.log(headers)
    if (statusCode > 400) return this.handleParseId(link, ++retryNum)
    return this.regExps.listDetailLink.test(url)
      ? url.replace(this.regExps.listDetailLink, '$1')
      : url.replace(this.regExps.listDetailLink2, '$1')
  },

  async getListId(id) {
    let cookie
    if (/###/.test(id)) {
      const [url, token] = id.split('###')
      id = url
      cookie = `MUSIC_U=${token}`
    }
    if (/[?&:/]/.test(id)) {
      if (this.regExps.listDetailLink.test(id)) {
        id = id.replace(this.regExps.listDetailLink, '$1')
      } else if (this.regExps.listDetailLink2.test(id)) {
        id = id.replace(this.regExps.listDetailLink2, '$1')
      } else {
        id = await this.handleParseId(id)
      }
      // console.log(id)
    }
    return { id, cookie }
  },

  async getListDetail(rawId, page, tryNum = 0) {
    // 获取歌曲列表内的音乐
    if (tryNum > 2) return Promise.reject(new Error('try max num'))

    const { id, cookie } = await this.getListId(rawId)
    if (cookie) this.cookie = cookie

    // 将 linuxapi 调用替换为 weapi 调用
    const requestObj_listDetail = httpFetch('https://music.163.com/weapi/v3/playlist/detail', {
      method: 'post',
      headers: {
        'User-Agent':
          'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
        origin: 'https://music.163.com',
        Referer: 'https://music.163.com',
        cookie: this.cookie,
      },
      form: weapi({
        id,
        n: this.limit_song,
        s: 8,
        csrf_token: '',
      }),
    })

    const { statusCode, body } = await requestObj_listDetail.promise
    if (statusCode !== 200 || body.code !== this.successCode) {
      if (body.code === 401) {
        throw new Error(body.message || '该歌单为隐私歌单或需要登录')
      }
      return this.getListDetail(rawId, page, ++tryNum)
    }
    if (!body.playlist.trackIds || body.playlist.trackIds.length === 0) {
      return {
        list: [],
        page: 1,
        limit: this.limit_song,
        total: 0,
        source: 'wy',
        info: {
          play_count: formatPlayCount(body.playlist.playCount),
          name: body.playlist.name,
          img: body.playlist.coverImgUrl,
          desc: body.playlist.description,
          author: body.playlist.creator.nickname,
          userId: body.playlist.userId,
        },
      }
    }

    let limit = 1000
    let rangeStart = (page - 1) * limit
    let list
    if (body.playlist.trackIds.length == body.privileges.length) {
      list = this.filterListDetail(body)
    } else {
      try {
        list = (
          await musicDetailApi.getList(
            body.playlist.trackIds.slice(rangeStart, limit * page).map((trackId) => trackId.id)
          )
        ).list
      } catch (err) {
        console.log(err)
        if (err.message == 'try max num') {
          throw err
        } else {
          return this.getListDetail(rawId, page, ++tryNum)
        }
      }
    }

    return {
      list,
      page,
      limit,
      total: body.playlist.trackIds.length,
      source: 'wy',
      info: {
        play_count: formatPlayCount(body.playlist.playCount),
        name: body.playlist.name,
        img: body.playlist.coverImgUrl,
        desc: body.playlist.description,
        author: body.playlist.creator.nickname,
        userId: body.playlist.userId,
      },
    };
  },
  filterListDetail({ playlist: { tracks }, privileges }) {
    // console.log(tracks, privileges)
    const list = []
    tracks.forEach((item, index) => {
      const types = []
      const _types = {}
      let size
      let privilege = privileges[index]
      if (privilege.id !== item.id) privilege = privileges.find((p) => p.id === item.id)
      if (!privilege) return

      if (privilege.maxBrLevel == 'hires') {
        size = item.hr ? sizeFormate(item.hr.size) : null
        types.push({ type: 'hires', size })
        _types.hires = {
          size,
        }
      }
      switch (privilege.maxbr) {
        case 999000:
          size = item.sq ? sizeFormate(item.sq.size) : null;
          types.push({ type: 'flac', size })
          _types.flac = {
            size,
          }
        case 320000:
          size = item.h ? sizeFormate(item.h.size) : null
          types.push({ type: '320k', size })
          _types['320k'] = {
            size,
          }
        case 192000:
        case 128000:
          size = item.l ? sizeFormate(item.l.size) : null
          types.push({ type: '128k', size })
          _types['128k'] = {
            size,
          }
      }

      types.reverse()

      if (item.pc) {
        list.push({
          singer: item.pc.ar ?? '',
          artists: item.ar,
          name: item.pc.sn ?? '',
          alias: item.alia && item.alia.length ? item.alia[0] : '',
          albumName: item.pc.alb ?? '',
          albumId: item.al?.id,
          source: 'wy',
          interval: formatPlayTime(item.dt / 1000),
          songmid: item.id,
          img: item.al?.picUrl ?? '',
          lrc: null,
          otherSource: null,
          types,
          _types,
          typeUrl: {},
          meta: {
            songId: item.id,
            fee: item.fee,
            albumName: item.pc.alb ?? '',
            albumId: item.al?.id,
            picUrl: item.al?.picUrl,
            qualitys: types,
            _qualitys: _types,
            originCoverType: item.originCoverType,
            noCopyrightRcmd: item.noCopyrightRcmd,
            mv: item.mv,
          },
        })
      } else {
        list.push({
          singer: formatSingerName(item.ar, 'name'),
          artists: item.ar,
          name: item.name ?? '',
          alias: item.alia && item.alia.length ? item.alia[0] : '',
          albumName: item.al?.name,
          albumId: item.al?.id,
          source: 'wy',
          interval: formatPlayTime(item.dt / 1000),
          songmid: item.id,
          img: item.al?.picUrl,
          lrc: null,
          otherSource: null,
          types,
          _types,
          typeUrl: {},
          meta: {
            songId: item.id,
            fee: item.fee,
            albumName: item.al?.name,
            albumId: item.al?.id,
            picUrl: item.al?.picUrl,
            qualitys: types,
            _qualitys: _types,
            originCoverType: item.originCoverType,
            noCopyrightRcmd: item.noCopyrightRcmd,
            mv: item.mv,
          }
        })
      }
    })
    return list
  },

  // 获取列表数据
  getList(sortId, tagId, page, tryNum = 0) {
    if (tryNum > 2) return Promise.reject(new Error('try max num'))
    if (this._requestObj_list) this._requestObj_list.cancelHttp()
    this._requestObj_list = httpFetch('https://music.163.com/weapi/playlist/list', {
      method: 'post',
      form: weapi({
        cat: tagId || '全部', // 全部,华语,欧美,日语,韩语,粤语,小语种,流行,摇滚,民谣,电子,舞曲,说唱,轻音乐,爵士,乡村,R&B/Soul,古典,民族,英伦,金属,朋克,蓝调,雷鬼,世界音乐,拉丁,另类/独立,New Age,古风,后摇,Bossa Nova,清晨,夜晚,学习,工作,午休,下午茶,地铁,驾车,运动,旅行,散步,酒吧,怀旧,清新,浪漫,性感,伤感,治愈,放松,孤独,感动,兴奋,快乐,安静,思念,影视原声,ACG,儿童,校园,游戏,70后,80后,90后,网络歌曲,KTV,经典,翻唱,吉他,钢琴,器乐,榜单,00后
        order: sortId, // hot,new
        limit: this.limit_list,
        offset: this.limit_list * (page - 1),
        total: true,
      }),
    })
    return this._requestObj_list.promise.then(({ body }) => {
      // console.log(body)
      if (body.code !== this.successCode) return this.getList(sortId, tagId, page, ++tryNum)
      return {
        list: this.filterList(body.playlists),
        total: parseInt(body.total),
        page,
        limit: this.limit_list,
        source: 'wy',
      }
    })
  },
  filterList(rawData) {
    // console.log(rawData)
    return rawData.map((item) => ({
      play_count: formatPlayCount(item.playCount),
      id: String(item.id),
      author: item.creator.nickname,
      name: item.name,
      time: item.createTime ? dateFormat(item.createTime, 'Y-M-D') : '',
      img: item.coverImgUrl,
      grade: item.grade,
      total: item.trackCount,
      desc: item.description,
      source: 'wy',
      userId: item.userId,
    }))
  },

  // 获取标签
  getTag(tryNum = 0) {
    if (this._requestObj_tags) this._requestObj_tags.cancelHttp()
    if (tryNum > 2) return Promise.reject(new Error('try max num'))
    this._requestObj_tags = httpFetch('https://music.163.com/weapi/playlist/catalogue', {
      method: 'post',
      form: weapi({}),
    })
    return this._requestObj_tags.promise.then(({ body }) => {
      // console.log(JSON.stringify(body))
      if (body.code !== this.successCode) return this.getTag(++tryNum)
      return this.filterTagInfo(body)
    })
  },
  filterTagInfo({ sub, categories }) {
    const subList = {}
    for (const item of sub) {
      if (!subList[item.category]) subList[item.category] = []
      subList[item.category].push({
        parent_id: categories[item.category],
        parent_name: categories[item.category],
        id: item.name,
        name: item.name,
        source: 'wy',
      })
    }

    const list = []
    for (const key of Object.keys(categories)) {
      list.push({
        name: categories[key],
        list: subList[key],
        source: 'wy',
      })
    }
    return list
  },

  // 获取热门标签
  getHotTag(tryNum = 0) {
    if (this._requestObj_hotTags) this._requestObj_hotTags.cancelHttp()
    if (tryNum > 2) return Promise.reject(new Error('try max num'))
    this._requestObj_hotTags = httpFetch('https://music.163.com/weapi/playlist/hottags', {
      method: 'post',
      form: weapi({}),
    })
    return this._requestObj_hotTags.promise.then(({ body }) => {
      // console.log(JSON.stringify(body))
      if (body.code !== this.successCode) return this.getTag(++tryNum)
      return this.filterHotTagInfo(body.tags)
    })
  },
  filterHotTagInfo(rawList) {
    return rawList.map((item) => ({
      id: item.playlistTag.name,
      name: item.playlistTag.name,
      source: 'wy',
    }))
  },

  getTags() {
    return Promise.all([this.getTag(), this.getHotTag()]).then(([tags, hotTag]) => ({
      tags,
      hotTag,
      source: 'wy',
    }))
  },

  async getDetailPageUrl(rawId) {
    const { id } = await this.getListId(rawId)
    return `https://music.163.com/#/playlist?id=${id}`
  },

  search(text, page, limit = 20) {
    return eapiRequest('/api/cloudsearch/pc', {
      s: text,
      type: 1000, // 1: 单曲, 10: 专辑, 100: 歌手, 1000: 歌单, 1002: 用户, 1004: MV, 1006: 歌词, 1009: 电台, 1014: 视频
      limit,
      total: page == 1,
      offset: limit * (page - 1),
    }).promise.then(({ body }) => {
      if (body.code != this.successCode) throw new Error('filed')
      // console.log(body)
      return {
        list: this.filterList(body.result.playlists),
        limit,
        total: body.result.playlistCount,
        source: 'wy',
      }
    })
  },
}

// getList
// getTags
// getListDetail


},
"utils/musicSdk/wy/dailyRec":function(module,exports){
const { httpFetch }=__require("utils/request");
const musicDetailApi=__default(__require("utils/musicSdk/wy/musicDetail"));
const { weapi }=__require("utils/musicSdk/wy/utils/crypto");
const settingState=__default(__require("store/setting/state"));

module.exports.default = {
  _requestObj: null,
  async getList(cookie, retryNum = 0) {
    if (this._requestObj) this._requestObj.cancelHttp()
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1]
      const _requestObj = httpFetch('https://music.163.com/weapi/v3/discovery/recommend/songs', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          offset: 0,
          total: true,
          limit: 30,
          csrf_token: csrfToken || '',
        }),
      })
      const { body, statusCode } = await _requestObj.promise

      if (statusCode !== 200 || body.code !== 200 || !body.data) {
        throw new Error('获取每日推荐失败或返回数据无效');
      }

      const filteredList = await musicDetailApi.filterList({ songs: body.data.dailySongs, privileges: [] });
      return {
        list: filteredList,
        source: 'wy',
      }
    } catch (error) {
      console.log(`获取日推失败，正在进行第 ${retryNum + 1} 次重试...`, error.message)
      return this.getList(cookie, retryNum + 1)
    }
  },

  async saveStylizedTag(cookie, categoryId, tagIds, retryNum = 0) {
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1]
      const tagsStr = JSON.stringify({ categoryId, tagIds })
      const requestObj = httpFetch(`https://music.163.com/weapi/homepage/daily/song/tag/save?csrf_token=${csrfToken || ''}`, {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          tags: tagsStr,
          csrf_token: csrfToken || '',
        }),
      })
      const { body, statusCode } = await requestObj.promise

      if (statusCode !== 200 || body.code !== 200) {
        throw new Error('保存风格化标签失败');
      }

      return true
    } catch (error) {
      console.log(`保存风格化标签失败，正在进行第 ${retryNum + 1} 次重试...`, error.message)
      return this.saveStylizedTag(cookie, categoryId, tagIds, retryNum + 1)
    }
  },

  async getStylizedList(cookie, retryNum = 0) {
    if (this._requestObj) this._requestObj.cancelHttp()
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1]

      const _requestObj = httpFetch(`https://music.163.com/weapi/homepage/category/daily/song/list?csrf_token=${csrfToken || ''}`, {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          csrf_token: csrfToken || '',
        }),
      })
      this._requestObj = _requestObj
      const { body, statusCode } = await _requestObj.promise

      if (statusCode !== 200 || body.code !== 200 || !body.data) {
        throw new Error('获取风格化推荐失败或返回数据无效');
      }

      const filteredList = await musicDetailApi.filterList({ songs: body.data.dailySongs, privileges: [] });
      return {
        list: filteredList,
        source: 'wy',
      }
    } catch (error) {
      console.log(`获取风格化推荐失败，正在进行第 ${retryNum + 1} 次重试...`, error.message)
      return this.getStylizedList(cookie, retryNum + 1)
    }
  },

  async getRecPlaylists(cookie, retryNum = 0) {
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const _requestObj = httpFetch('https://music.163.com/weapi/v1/discovery/recommend/resource', {
        method: 'post',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          csrf_token: '',
        }),
      })
      const { body, statusCode } = await _requestObj.promise
      if (statusCode !== 200 || body.code !== 200) throw new Error('获取每日推荐歌单失败')
      return body.recommend || []
    } catch (error) {
      return this.getRecPlaylists(cookie, retryNum + 1);
    }
  },

  async getSimilarSongs(songId, limit = 10, offset = 0, retryNum = 0) {
    const maxRetries = 3
    const retryDelay = 1000

    const cookie = settingState.setting['common.wy_cookie']
    if (!cookie) return Promise.reject(new Error('未设置Cookie'))

    try {
      const requestObj = httpFetch('https://music.163.com/weapi/v1/discovery/simiSong', {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          songid: songId,
          limit,
          offset,
        }),
      })
      const { body, statusCode } = await requestObj.promise
      if (statusCode !== 200 || body.code !== 200) {
        throw new Error((body && body.message) || '获取相似歌曲失败')
      }
      return body.songs
    } catch (error) {
      console.error(`获取相似歌曲失败 (尝试 ${retryNum + 1}/${maxRetries}):`, error)
      if (retryNum < maxRetries - 1) {
        await new Promise(resolve => setTimeout(resolve, retryDelay))
        return this.getSimilarSongs(songId, limit, offset, retryNum + 1)
      } else {
        console.error('获取相似歌曲失败 (已达最大重试次数)', error)
        throw error
      }
    }
  },

  async getHeartbeatModeList(cookie, playlistId, songId, retryNum = 0) {
    if (retryNum > 2) return Promise.reject(new Error('try max num'))

    try {
      const csrfToken = (cookie.match(/_csrf=([^(;|$)]+)/) || [])[1]
      const requestObj = httpFetch(`https://music.163.com/weapi/playmode/intelligence/list?csrf_token=${csrfToken || ''}`, {
        method: 'post',
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36 Edg/108.0.1462.54',
          origin: 'https://music.163.com',
          Referer: 'https://music.163.com',
          cookie,
        },
        form: weapi({
          playlistId,
          songId,
          type: 'fromPlayOne',
          startMusicId: songId,
          count: '150',
          csrf_token: csrfToken || '',
        }),
      })

      const { body, statusCode } = await requestObj.promise

      if (statusCode !== 200 || body.code !== 200) {
        throw new Error('获取心动模式列表失败')
      }

      const ids = (body.data || []).map(item => item.id || item.songInfo?.id).filter(id => id)
      if (!ids.length) return { list: [], source: 'wy' }
      return await musicDetailApi.getList(ids)
    } catch (error) {
      console.log(`获取心动模式列表失败，正在进行第 ${retryNum + 1} 次重试...`, error.message)
      return this.getHeartbeatModeList(cookie, playlistId, songId, retryNum + 1)
    }
  },
}


}
};
const __cache={};
function __default(x){return x&&x.default!==undefined?x.default:x;}
function __require(k){if(__overrides[k])return __overrides[k];if(k.startsWith('@external/'))return require(k.slice(10));if(__cache[k])return __cache[k].exports;const m={exports:{}};__cache[k]=m;if(!__modules[k])throw Error('Module unavailable: '+k);__modules[k](m,m.exports);return m.exports;}
globalThis.__lxSearch=async(p,q,page)=>__default(__require('utils/musicSdk/'+p+'/musicSearch')).search(q,page,30,0,{enableSerpApi:false});
globalThis.__lxQqMvSearch=async(q,page)=>__default(__require('utils/musicSdk/tx/musicSearch')).musicSearch(q,page,20,0,4);
globalThis.__lxLyric=async(p,info)=>{const m=__default(__require('utils/musicSdk/'+p+'/lyric'));const r=typeof m==='function'?m(info.songmid||info.id):m.getLyric(info.songmid||info.id,info);return r.promise?await r.promise:await r;};
globalThis.__lxAccount=()=>__default(__require('utils/musicSdk/wy/user'));
globalThis.__lxAccountUrl=(info,q)=>__require('utils/musicSdk/wy/api-cookie').getMusicUrl(info,q,0,true).promise;
globalThis.__lxPlaylist=(id,page)=>__default(__require('utils/musicSdk/wy/songList')).getListDetail(id,page);
globalThis.__lxDaily=()=>__default(__require('utils/musicSdk/wy/dailyRec')).getList(__accountCookie);
