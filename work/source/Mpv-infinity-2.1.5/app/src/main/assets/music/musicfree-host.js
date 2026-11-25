/* SPDX-License-Identifier: AGPL-3.0-or-later
 * MusicFree CommonJS protocol adapter; host implementation, no third-party source credentials.
 */
(function(){
  const modules=globalThis.__mfModules;
  const axios=modules.axios;
  axios.defaults.adapter=async function(config){
    if(config.cancelToken)config.cancelToken.throwIfRequested();
    if(config.signal&&config.signal.aborted)throw new axios.CanceledError();
    let url=config.url;
    if(config.baseURL&&!/^https?:\/\//i.test(url))url=config.baseURL.replace(/\/$/,'')+'/'+String(url).replace(/^\//,'');
    url=axios.getUri({...config,url,baseURL:undefined});
    const headers={};Object.entries(config.headers||{}).forEach(([key,value])=>{if(value!=null)headers[key]=String(value)});
    const request=__httpFetch(url,{method:config.method,headers,body:config.data,timeout:config.timeout});
    const cancel=()=>request.cancel();
    if(config.cancelToken)config.cancelToken.subscribe(cancel);
    if(config.signal)config.signal.addEventListener('abort',cancel);
    try{
      const raw=await request.promise;
      let data=raw.raw;
      if(config.responseType==='arraybuffer')data=modules.buffer.Buffer.from(raw.base64||'','base64');
      else if(config.responseType&& !['json','text'].includes(config.responseType))throw Error('暂不支持此 MusicFree 响应类型：'+config.responseType);
      const response={data,status:raw.statusCode,statusText:'',headers:raw.headers,config,request:{}};
      if(!config.validateStatus||config.validateStatus(response.status))return response;
      throw new axios.AxiosError('Request failed with status code '+response.status,undefined,config,{},response);
    }finally{
      if(config.cancelToken)config.cancelToken.unsubscribe(cancel);
      if(config.signal)config.signal.removeEventListener('abort',cancel);
    }
  };
  function dependency(name){
    if(Object.prototype.hasOwnProperty.call(modules,name))return modules[name];
    throw Error('MusicFree 插件依赖暂不支持：'+name+'，请使用已打包依赖的 CommonJS 插件');
  }
  const normalize=value=>String(value||'').normalize('NFKC').toLowerCase().replace(/[\s\p{P}\p{S}]/gu,'');
  const artist=value=>Array.isArray(value)?value.map(x=>typeof x==='string'?x:x.name||x.title||'').join('、'):String(value||'');
  function sameRecording(a,b,samePlatform){
    if(!normalize(a.title)||normalize(a.title)!==normalize(b.title))return false;
    const aa=normalize(artist(a.artist)),ba=normalize(artist(b.artist));
    const ad=Number(a.duration),bd=Number(b.duration);
    if(ad&&bd&&Math.abs(ad-bd)>8)return false;
    // Native IDs are authoritative when a plugin abbreviates a collaboration's artist list.
    // Generic/cross-platform plugins must still match the full artist name.
    const id=String(a.id||'').trim();
    if(samePlatform&&id&&[b.id,b.songmid,b.songId,b.hash,b.rid].some(value=>value!=null&&String(value).trim()===id))return true;
    return !!aa&&!!ba&&aa===ba;
  }
  function nativePlatform(plugin){
    const name=String(plugin.platform||'').toLowerCase();
    for(const [id,pattern] of [['wy',/网易|netease/],['tx',/qq音乐|qq音樂|qq\s*music|腾讯|騰訊/],['kg',/酷狗|kugou/],['kw',/酷我|kuwo/],['mg',/咪咕|migu/]])if(pattern.test(name))return id;
    if(['wy','tx','kg','kw','mg'].includes(name))return name;
    return null;
  }
  const qualities={'128k':'low','320k':'standard',flac:'high',flac24bit:'super',hires:'super'};
  globalThis.__loadMusicSource=function(factory){
    const module={exports:{}};
    factory(module,module.exports,dependency);
    let plugin=module.exports;
    if(plugin&&plugin.default&&typeof plugin.default==='object')plugin=plugin.default;
    if(!plugin||typeof plugin.platform!=='string'||(!plugin.getMediaSource&&!plugin.search))return; // LX uses its event handler.
    const platform=nativePlatform(plugin);
    if(!platform&&typeof plugin.search!=='function')throw Error('无法确定 MusicFree 插件对应的平台，且插件没有搜索能力');
    globalThis.__sourceInfo=async()=>{
      const result={};
      for(const p of platform?[platform]:['wy','tx','kg','kw','mg'])result[p]={type:'music',actions:['musicUrl'],qualitys:Object.keys(qualities)};
      result.__musicfree={name:String(plugin.platform).slice(0,100),version:String(plugin.version||'未声明').slice(0,100)};
      return result;
    };
    globalThis.__resolveMusic=async(p,info,q)=>{
      if(platform&&platform!==p)throw Error('MusicFree 插件不支持当前平台');
      const meta=info.__msMusicItem||{};
      const target={...info,id:meta.id||info.id||info.songmid||info.songId||info.hash||info.rid,
        title:meta.title||info.title||info.name,artist:artist(meta.artist||info.artist||info.singer),
        album:meta.album||info.albumName||'',artwork:meta.artwork||info.artwork||info.img||'',duration:meta.duration||0};
      delete target.__msMusicItem;
      let item=target;
      if(typeof plugin.search==='function'){
        const result=await plugin.search(target.title+' '+target.artist,1,'music');
        const rows=result&&Array.isArray(result.data)?result.data:[];
        const match=rows.find(row=>row&&sameRecording(target,row,platform===p));
        if(!match)throw Error('MusicFree 插件未找到歌名、歌手及时长匹配的歌曲，请换源');
        item={...match}; // Preserve plugin-specific identifiers and opaque fields.
      }
      item.platform=plugin.platform;
      const result=typeof plugin.getMediaSource==='function'?await plugin.getMediaSource(item,qualities[q]||'standard'):item;
      if(!result||typeof result.url!=='string'||!/^https?:\/\//.test(result.url))throw Error('MusicFree 插件未返回可用播放地址（请求音质：'+(qualities[q]||'standard')+'）');
      const headers={...(result.headers||{})};
      if(result.userAgent&&!Object.keys(headers).some(k=>k.toLowerCase()==='user-agent'))headers['User-Agent']=String(result.userAgent);
      return {url:result.url,headers};
    };
  };
})();
