/* SPDX-License-Identifier: AGPL-3.0-or-later
 * Account adapter built on the attributed LX NetEase crypto/user modules.
 * This file is loaded only in the built-in SDK context, never in an imported source context.
 */
globalThis.__wyRequest=async(path,data={})=>{
  if(!/^[a-zA-Z0-9/_-]+$/.test(path))throw Error('无效的平台请求');
  const crypto=__require('utils/musicSdk/wy/utils/crypto');
  const response=await __httpFetch('https://music.163.com/weapi/'+path,{method:'POST',headers:{Referer:'https://music.163.com/',Origin:'https://music.163.com'},form:crypto.weapi(data)}).promise;
  const code=response.body?.code;
  if(code!==200 && code!=='200'){
    if(path==='login/cellphone'||path==='sms/captcha/sent'||path==='nuser/account/get')
      throw __musicFailure('PARSE','网易云账号请求未成功',code);
    throw Error(response.body?.message||response.body?.msg||'平台请求失败，请检查登录状态');
  }
  return response;
};
globalThis.__wySms=(phone,country)=>__wyRequest('sms/captcha/sent',{cellphone:phone,ctcode:country});
globalThis.__wyPhoneLogin=async(phone,captcha,country)=>{
  const r=await __wyRequest('login/cellphone',{phone,captcha,countrycode:country,rememberLogin:true});
  // Native transport has already checked the origin and parsed each cookie.
  return {cookie:r.headers['set-cookie']||'',uid:r.body.account?.id??r.body.profile?.userId};
};
globalThis.__wyVerifyPhoneSession=async()=>{
  const token=(__accountCookie.match(/(?:^|;\s*)__csrf=([^;]*)/)||[])[1]||'';
  const {body}=await __wyRequest('nuser/account/get',{csrf_token:token});
  return {account:{id:body.account?.id},profile:{userId:body.profile?.userId,
    nickname:body.profile?.nickname,avatarUrl:body.profile?.avatarUrl}};
};
globalThis.__wyContent=async(kind,page,id)=>{
  const offset=(page-1)*30;
  const a=__lxAccount();
  if(kind==='daily')return {songs:(await __lxDaily()).list,normalized:true};
  if(kind==='playlist'){const p=await __lxPlaylist(id,page);return {songs:p.list,normalized:true,more:page<p.allPage};}
  if(kind==='profile')return (await __wyRequest('nuser/account/get')).body.profile||{};
  if(kind==='my'||kind==='sub'){
    const uid=await a.getUid(__accountCookie);
    const all=await a.getUserPlaylists(uid,__accountCookie);
    const rows=all.filter(p=>kind==='my'?String(p.creator?.userId)===String(uid):String(p.creator?.userId)!==String(uid));
    return {items:rows.slice(offset,offset+30),more:rows.length>offset+30};
  }
  if(kind==='liked'){
    const uid=await a.getUid(__accountCookie),all=await a.getLikedSongList(uid,__accountCookie),ids=all.slice(offset,offset+30);
    if(!ids.length)return {songs:[],more:false};
    const r=(await __wyRequest('v3/song/detail',{c:JSON.stringify(ids.map(id=>({id}))),ids:JSON.stringify(ids)})).body;
    return {songs:r.songs||[],more:all.length>offset+30};
  }
  if(kind==='heartbeat'){
    // Reuse the bundled LX implementation. This adapter only supplies real account context.
    if(page>1)return {songs:[],normalized:true,more:false};
    const uid=await a.getUid(__accountCookie);
    const ids=await a.getLikedSongList(uid,__accountCookie);
    if(!ids.length)throw Error('心动模式需要网易云账号中至少有一首喜欢的歌曲');
    const playlists=await a.getUserPlaylists(uid,__accountCookie);
    const liked=playlists.find(p=>Number(p.specialType)===5&&String(p.creator?.userId)===String(uid));
    if(!liked?.id)throw Error('未找到网易云喜欢歌单，请检查账号登录状态');
    const seed=ids[Math.floor(Math.random()*ids.length)];
    const daily=__default(__require('utils/musicSdk/wy/dailyRec'));
    const result=await daily.getHeartbeatModeList(__accountCookie,liked.id,seed);
    return {songs:result.list||[],normalized:true,more:false};
  }
  if(kind==='albums'){const rows=await a.getSubAlbumList(30,offset);return {items:rows,itemKind:'album',more:rows.length===30};}
  if(kind==='artists'){const rows=await a.getSublist(30,offset);return {items:rows,itemKind:'artist',more:rows.length===30};}
  if(kind==='album')return {songs:(await __wyRequest('v1/album/'+id)).body.songs||[]};
  if(kind==='artist')return {songs:(await __wyRequest('v1/artist/'+id)).body.hotSongs||[]};
  if(kind==='fm')return {songs:(await __wyRequest('v1/radio/get')).body.data||[]};
  if(kind==='new'){
    const response=await __httpFetch('https://music.163.com/api/discovery/newAlbum',{method:'GET',headers:{Referer:'https://music.163.com/'}}).promise;
    if(response.statusCode!==200||response.body.code!==200)throw Error(response.body.message||'最新专辑暂不可用');
    return {items:response.body.albums||[],itemKind:'album'};
  }
  if(kind==='cloud'){
    const r=(await __wyRequest('v1/cloud/get',{limit:30,offset})).body;
    return {songs:(r.data||[]).map(v=>({...v.simpleSong,id:v.songId||v.simpleSong?.id,name:v.songName||v.simpleSong?.name})),more:r.hasMore||false};
  }
  throw Error('该平台暂不支持此内容');
};
