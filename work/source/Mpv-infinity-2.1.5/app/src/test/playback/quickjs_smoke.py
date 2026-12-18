#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Offline host bootstrap check using the compiled JsBindings polyfill and a native QuickJS engine.

Usage: python3 quickjs_smoke.py /path/to/bindings.js
The Android host functions are fixtures. This cannot verify the Android JNI bridge.
"""
import json
import sys
from pathlib import Path
from urllib.parse import urlsplit

import quickjs

ASSETS = Path(__file__).resolve().parents[2] / "main/assets/music"
POLYFILL = Path(sys.argv[1]).read_text(encoding="utf-8")


def parse_url(url):
    parts = urlsplit(url)
    return json.dumps(dict(protocol=parts.scheme + ":", host=parts.netloc, hostname=parts.hostname,
                           port=str(parts.port or ""), pathname=parts.path, search=parts.query, hash=""))


def bootstrap(sdk):
    engine = quickjs.Context()
    engine.set_memory_limit(64 * 1024 * 1024)
    engine.add_callable("__parse_url", parse_url)
    engine.add_callable("__crypto_utf8_to_hex", lambda s: s.encode().hex())
    engine.add_callable("__crypto_hex_to_utf8", lambda s: bytes.fromhex(s).decode())
    engine.eval("""
      const __get_scraper_id = () => "fixture", __get_scraper_settings = () => "{}",
        __get_tmdb_api_key = () => "", __crypto_digest_hex = () => "0".repeat(40),
        __crypto_get_random_values_hex = n => "00".repeat(n), __music_aes = () => "", __music_rsa = () => "";
      const console = {log(){}, warn(){}, error(){}, info(){}, debug(){}};
      let response = {}, statusCode = 200, calls = [], codes = [];
      const __music_http = async (id, url, method, headers) => {
        calls.push({url, headers:JSON.parse(headers)});
        return JSON.stringify({status:statusCode, body:JSON.stringify(response)});
      };
      const __music_abort = () => {}, __music_delay = async () => {};
    """)
    if sdk:
        engine.eval("const __music_status = (id, code) => codes.push(code);")
    else:
        engine.eval("const __music_diagnostic = () => {}, __music_match = () => 100;")
    engine.eval(POLYFILL)
    for name in (["host", "sdk", "platform"] if sdk else ["host", "musicfree-dependencies", "musicfree-host"]):
        engine.eval((ASSETS / (name + ".js")).read_text(encoding="utf-8"))
    return engine


def check(engine, case, expression, expected):
    engine.eval("globalThis.result = undefined; (async()=>{" + expression +
                "})().then(v=>result=JSON.stringify(v),e=>result=JSON.stringify({error:String(e)}))")
    for _ in range(1000):
        if not engine.execute_pending_job():
            break
    result = engine.eval("result")
    if not result or json.loads(result) != expected:
        raise AssertionError(f"{case}: {result!r}")
    print("PASS", case)


sdk = bootstrap(True)
check(sdk, "QQ-502", """
  response={code:0,req:{code:502}}; statusCode=502;
  try { await __lxSearch('tx','Demo',1); } catch(e) { return [e.musicKind,calls.length,codes[0]]; }
""", ["HTTP", 1, "502"])
check(sdk, "Migu-mixed", """
  statusCode=200;
  response={code:'000000',songResultData:{totalCount:1,resultList:[null,
    [{songId:'1',name:'Demo',copyrightId:'test',singerList:[{name:'Band'}],duration:180}]]}};
  const {list}=await __lxSearch('mg','Demo',1);
  return [list.length,list[0].singer,list[0].interval];
""", [1, "Band", "3:00"])
check(sdk, "account-scope", """
  calls=[]; __accountPlatform='wy'; __accountCookie='fixture';
  for (const u of ['https://music.163.com/test','https://music.163.com.invalid/test','http://music.163.com/test'])
    await __httpFetch(u).promise;
  return calls.map(c=>Boolean(c.headers.Cookie));
""", [True, False, False])
check(sdk, "NetEase-preview", """
  response={code:200,data:[{id:12,url:'https://fixture.invalid/test',isTrial:1}]};
  try { await __lxAccountUrl({songmid:'12'},'320k'); } catch(e) { return e.musicKind || String(e); }
""", "PREVIEW")
plugin = bootstrap(False)
check(plugin, "MusicFree-no-grant", """
  __loadMusicSource(function(module) {
    module.exports={platform:'咪咕',getMediaSource:async()=>({url:'https://fixture.invalid/test',is_drm:1})};
  });
  try { await __resolveMusic('mg',{id:'1',name:'Demo',singer:'Band'},'128k'); }
  catch(e) { return e.musicKind || String(e); }
""", "PERMISSION")
lx = bootstrap(False)
check(lx, "LX-event", """
  __loadMusicSource(function() {
    lx.on(lx.EVENT_NAMES.request, async ({source,info})=>[source,info.type]);
    lx.send(lx.EVENT_NAMES.inited,{status:true,sources:{mg:{actions:['musicUrl']}}});
  });
  return await __resolveMusic('mg',{name:'Demo'},'128k');
""", ["mg", "128k"])
