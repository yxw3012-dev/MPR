/* SPDX-License-Identifier: AGPL-3.0-or-later
 * LX event/request shape adapted from LX-X Music (Apache-2.0); see NOTICE.txt.
 * Host implementation for the existing Mpv∞ QuickJS engine; no React Native dependency.
 */
var __accountCookie='';
var __accountPlatform='wy';
const __quiet=()=>{};
let __nextTimer=0;const __timers=new Set();
globalThis.setTimeout=(fn,ms,...args)=>{const id=++__nextTimer;__timers.add(id);__music_delay(Math.max(0,Number(ms)||0)).then(()=>{if(__timers.delete(id))fn(...args)});return id};
globalThis.clearTimeout=id=>__timers.delete(id);
globalThis.setInterval=(fn,ms,...args)=>{const id=++__nextTimer;__timers.add(id);const tick=()=>__music_delay(Math.max(50,Number(ms)||0)).then(()=>{if(__timers.has(id)){fn(...args);tick()}});tick();return id};
globalThis.clearInterval=globalThis.clearTimeout;
class MusicBuffer extends Uint8Array {
  static from(x,enc){
    if(typeof x==='string'){
      if(enc==='base64'){let b=atob(x);return new MusicBuffer(Array.from(b,c=>c.charCodeAt(0)))}
      if(enc==='hex')return new MusicBuffer((x.match(/.{1,2}/g)||[]).map(v=>parseInt(v,16)));
      const h=__crypto_utf8_to_hex(x);return MusicBuffer.from(h,'hex');
    }
    return new MusicBuffer(x);
  }
  static alloc(n){return new MusicBuffer(n)}
  static concat(parts){let out=new MusicBuffer(parts.reduce((n,b)=>n+b.length,0)),at=0;for(const p of parts){out.set(p,at);at+=p.length}return out}
  toString(enc){const h=Array.from(this,b=>b.toString(16).padStart(2,'0')).join('');if(enc==='hex')return h;if(enc==='base64')return btoa(Array.from(this,b=>String.fromCharCode(b)).join(''));return __crypto_hex_to_utf8(h)}
}
globalThis.Buffer=MusicBuffer;
const __md5=s=>__crypto_digest_hex('MD5',String(s));
const __decode=s=>String(s||'').replace(/&amp;/g,'&').replace(/&quot;/g,'"').replace(/&#39;|&apos;/g,"'").replace(/&lt;/g,'<').replace(/&gt;/g,'>').replace(/&#(\d+);/g,(_,n)=>String.fromCodePoint(+n));
const __formatTime=s=>{s=Math.max(0,Math.floor(Number(s)||0));return Math.floor(s/60)+':'+String(s%60).padStart(2,'0')};
function __musicFailure(kind,message,code){
  const error=Error(message);
  error.musicKind=kind;
  if(code!=null&&/^-?[0-9]{1,12}$/.test(String(code)))error.musicCode=String(code);
  return error;
}
function __musicGrant(data){
  const marked=k=>data?.[k]!=null&&!['','0','false','none','null'].includes(String(data[k]).trim().toLowerCase());
  if(['freeTrialInfo','trialInfo','isTrial','is_preview','isPreview','is_trial'].some(marked))
    throw __musicFailure('PREVIEW','平台只提供试听');
  if(['drm','isDrm','is_drm','drm_tech_type','drmType','need_drm'].some(marked))
    throw __musicFailure('PERMISSION','受保护的媒体');
}
function __httpFetch(url,opts={}) {
  if(opts.formData!=null||opts.binary||ArrayBuffer.isView(opts.body)||opts.body instanceof ArrayBuffer)
    throw Error('不支持二进制或多段表单请求');
  let body=opts.body,headers={...(opts.headers||{})};
  // Cookies are supplied only to built-in SDK operations, and only to their platform domains.
  if(opts.accountCookie!==false&&__accountCookie){
    const address=new URL(url),host=address.hostname;
    const domain={wy:'music.163.com',tx:'qq.com',kg:'kugou.com'}[__accountPlatform];
    for(const key of Object.keys(headers))if(key.toLowerCase()==='cookie')delete headers[key];
    if((__accountPlatform!=='tx'||['u.y.qq.com','c.y.qq.com','y.qq.com'].includes(host))&&domain&&address.protocol==='https:'&&(!address.port||address.port==='443')&&
       !address.username&&!address.password&&(host===domain||host.endsWith('.'+domain)))headers['Cookie']=__accountCookie;
  }
  if(opts.form){body=Object.entries(opts.form).map(([k,v])=>encodeURIComponent(k)+'='+encodeURIComponent(typeof v==='object'?JSON.stringify(v):v)).join('&');headers['Content-Type']='application/x-www-form-urlencoded'}
  else if(body&&typeof body==='object'){body=JSON.stringify(body);headers['Content-Type']='application/json'}
  const method=String(opts.method||'GET').toUpperCase();
  const id='m'+Math.random().toString(36).slice(2);let cancelled=false;
  const promise=__music_http(id,String(url),method,JSON.stringify(headers),typeof body==='undefined'?'none':'text',body===undefined?'':String(body),opts.timeout||0).then(raw=>{
    if(cancelled)throw Error('请求已取消');const r=JSON.parse(raw);let data=r.body;try{data=JSON.parse(data)}catch{}
    // Only the built-in SDK has this host function. Never forward body text, headers or links.
    if(typeof __music_status==='function'){
      const code=data?.code!=null&&Number(data.code)!==0?data.code:(data?.req?.code??data?.error_code??data?.code);
      __music_status(id,/^-?[0-9]{1,12}$/.test(String(code))?String(code):'');
      // Built-in adapters must not treat a plausible JSON body as a successful HTTP response.
      // Imported modules retain their existing response/status contract.
      if(r.status<200||r.status>=300)throw __musicFailure('HTTP','HTTP '+r.status,code);
    }
    return {statusCode:r.status,headers:r.headers||{},body:data,raw:r.body,base64:r.bodyBase64};
  });
  const cancel=()=>{cancelled=true;__music_abort(id)};
  return {promise,cancelHttp:cancel,cancel};
}
let __handler=null,__initialized=false,__initResolve,__initReject;
const __initPromise=new Promise((resolve,reject)=>{__initResolve=resolve;__initReject=reject});
globalThis.lx={
  EVENT_NAMES:{request:'request',inited:'inited',updateAlert:'updateAlert'},env:'mobile',version:'2.0.0',currentScriptInfo:{},
  on(event,handler){if(event==='request'){__handler=handler;return Promise.resolve()}return Promise.reject(Error('不支持的事件'))},
  send(event,data){if(event==='inited'){if(__initialized)return Promise.reject(Error('重复初始化'));__initialized=true;if(!data||data.status===false){__initReject(Error(data&&data.message||'音源初始化失败'))}else __initResolve(data.sources||{});return Promise.resolve()}return Promise.resolve()},
  request(url,options,callback){const r=__httpFetch(url,options||{});r.promise.then(resp=>callback(null,resp,resp.body),e=>callback(e,null));return r.cancelHttp},
  utils:{crypto:{md5:__md5,randomBytes:n=>MusicBuffer.from(__crypto_get_random_values_hex(n),'hex'),
    aesEncrypt:(data,mode,key,iv)=>MusicBuffer.from(__music_aes(MusicBuffer.from(data).toString('base64'),MusicBuffer.from(key).toString('base64'),MusicBuffer.from(iv||[]).toString('base64'),mode==='aes-128-ecb'?'AES':'AES/CBC/PKCS7Padding',false),'base64'),
    rsaEncrypt:(data,key)=>MusicBuffer.from(__music_rsa(MusicBuffer.from(data).toString('base64'),key),'base64')},
    buffer:{from:(x,enc)=>MusicBuffer.from(x,enc),bufToString:(x,enc)=>MusicBuffer.from(x).toString(enc)}}
};
globalThis.__sourceInfo=async()=>{
  const declared=await __initPromise;
  if(typeof __handler!=='function')throw Error('音源未注册处理器');
  return declared;
};
globalThis.__resolveMusic=async(p,info,q,action='musicUrl')=>{const platforms=await __initPromise;if(!platforms[p]||!platforms[p].actions.includes(action))throw Error('音源不支持该平台或操作');if(!__handler)throw Error('音源未注册处理器');return await __handler({action,source:p,info:{musicInfo:info,type:q}})};
const __nativeCrypto={hashSHA1:async text=>__crypto_digest_hex("SHA-1",String(text)).toUpperCase(),aesEncryptSync:(data,key,iv,mode)=>__music_aes(data,key,iv,mode,false),aesDecryptSync:(data,key,iv,mode)=>__music_aes(data,key,iv,mode,true),rsaEncryptSync:(data,key)=>__music_rsa(data,key),AES_MODE:{CBC_128_PKCS7Padding:'AES/CBC/PKCS7Padding',ECB_128_NoPadding:'AES'},RSA_PADDING:{NoPadding:'RSA/ECB/NoPadding'}};
const __settings={setting:new Proxy({},{get:(_,k)=>k==='common.wy_cookie'?__accountCookie:k==='common.wy_isEnableSerpApi'?false:''})};
const __overrides={
  'utils/index':{decodeName:__decode,formatPlayTime:__formatTime,formatPlayCount:n=>String(n||0),sizeFormate:n=>String(n||''),dateFormat:n=>String(n||''),dateFormat2:n=>String(n||''),b64DecodeUnicode:s=>s?__crypto_hex_to_utf8(MusicBuffer.from(s,'base64').toString('hex')):''},
  'utils/request':{httpFetch:__httpFetch},
  'utils/nativeModules/crypto':__nativeCrypto,
  'utils/tools':{toMD5:__md5,toast:__quiet},
  'store/setting/state':__settings,
  'utils/musicSdk/api-source':{apis:()=>{throw Error('请使用音源解析器')},supportQuality:{}},
  'core/list':{updateListMusics:__quiet},'store/player/state':{playMusicInfo:null},'utils/listManage':{allMusicList:[]},
  'utils/data':{getWyUidCache:async()=>null,saveWyUidCache:async()=>{}},'store/user/action':{setWyVipType:__quiet},
  '@external/react-native-quick-md5':{stringMd5:__md5},'@external/react-native-quick-base64':{btoa:globalThis.btoa,atob:globalThis.atob},'@external/@babel/preset-env/lib/debug':{logPlugin:__quiet}
};
