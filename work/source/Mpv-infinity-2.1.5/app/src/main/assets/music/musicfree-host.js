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
  const artist=value=>Array.isArray(value)?value.map(x=>typeof x==='string'?x:x?.name||x?.title||'').join('、'):String(value||'');
  function duration(value){
    if(typeof value==='string'&&/^\d{1,3}:\d{2}(:\d{2})?$/.test(value))
      return value.split(':').reduce((sum,s)=>sum*60+Number(s),0);
    const n=Number(value);
    return Number.isFinite(n)&&n>0?Math.round(n):0;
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
    if(plugin.supportedSearchType!=null&&(!Array.isArray(plugin.supportedSearchType)||!plugin.supportedSearchType.includes('music')))
      throw Error('插件未声明音乐搜索能力');
    if(typeof plugin.getMediaSource!=='function')throw Error('仅能搜索，未声明播放处理器');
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
        __music_diagnostic(0,0);
        let result;
        try{result=await plugin.search(target.title+' '+target.artist,1,'music')}
        catch(e){throw __musicFailure('SEARCH_FAILED',String(e?.message||'MusicFree 搜索异常'))}
        const rows=Array.isArray(result)?result:result?.data;
        if(!Array.isArray(rows))throw __musicFailure('PARSE','MusicFree 歌曲列表结构异常');
        __music_diagnostic(1,rows.length);
        if(!rows.length)throw __musicFailure('SEARCH_EMPTY','MusicFree 没有搜索结果');
        let best=null,score=0,tied=false;
        for(const row of rows.slice(0,30)){
          if(!row||typeof row.title!=='string')continue;
          const exact=platform===p&&target.id!=null&&[row.id,row.songmid,row.songId,row.hash,row.rid]
            .some(id=>id!=null&&String(id)===String(target.id));
          const rank=__music_match(row.title.slice(0,256),artist(row.artist).slice(0,256),
            String(row.album?.name||row.album||'').slice(0,256),duration(row.duration),exact);
          if(rank>score){score=rank;best=row;tied=false}
          else if(rank>0&&rank===score&&(row.id==null||best.id==null||String(row.id)!==String(best.id)))tied=true;
        }
        __music_diagnostic(2,score);
        if(!best||tied)throw __musicFailure('MATCH_REJECTED','MusicFree 未找到同一录音');
        item={...best}; // Preserve plugin-specific identifiers and opaque fields.
      }
      item.platform=plugin.platform;
      const result=await plugin.getMediaSource(item,qualities[q]||'standard');
      __musicGrant(result);
      if(!result||typeof result.url!=='string'||!/^https?:\/\//.test(result.url))throw Error('MusicFree 插件未返回可用播放地址（请求音质：'+(qualities[q]||'standard')+'）');
      const headers={...(result.headers||{})};
      if(result.userAgent&&!Object.keys(headers).some(k=>k.toLowerCase()==='user-agent'))headers['User-Agent']=String(result.userAgent);
      const quality=Object.keys(qualities).find(key=>qualities[key]===result.quality);
      const noStore=result.maxAge===0||result.maxAge==='0'||/no-store|no-cache/i.test(String(result.cacheControl||''));
      const expiry=[result.expiresAtMillis];
      if(Number.isSafeInteger(result.maxAge)&&result.maxAge>0)expiry.push(Date.now()+1000*Math.min(result.maxAge,3600));
      const bounds=expiry.filter(value=>value!=null);
      if(bounds.some(value=>!Number.isSafeInteger(value)||value<=0))throw __musicFailure('EXPIRED','授权有效期无效');
      return {url:result.url,headers,quality,noStore,expiresAtMillis:bounds.length?Math.min(...bounds):undefined};
    };
  };
})();
