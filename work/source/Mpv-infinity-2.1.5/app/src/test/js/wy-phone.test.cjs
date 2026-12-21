const { test } = require('node:test')
const assert = require('node:assert/strict')
const vm = require('node:vm')
const fs = require('node:fs')
const path = require('node:path')
function adapter(body) {
  const context = {
    __require: () => ({ weapi: value => value }),
    __accountCookie: 'MUSIC_U=fixture; __csrf=sample',
    __httpFetch: () => ({promise: Promise.resolve({body, headers:{'set-cookie':'MUSIC_U=fixture'}})}),
    __musicFailure: (kind, message, code) => Object.assign(Error(message), { code }),
  }
  vm.runInNewContext(fs.readFileSync(path.join(__dirname,'../../main/assets/music/platform.js'),'utf8'),context)
  return context
}
test('login accepts numeric and string success codes and verifies account identity', async () => {
  for (const code of [200,'200']) {
    const api=adapter({code,account:{id:42}})
    const result=await api.__wyPhoneLogin('fixture','fake','86')
    assert.equal(result.uid,42)
    assert.equal(result.cookie,'MUSIC_U=fixture')
    assert.equal((await api.__wyVerifyPhoneSession()).account.id,42)
  }
})
test('login failures preserve code without propagating server messages',async () => {
  await assert.rejects(adapter({code:123,message:'sensitive'}).__wyPhoneLogin('fixture','fake','86'),
    error=>error.code===123 && !error.message.includes('sensitive'))
})
