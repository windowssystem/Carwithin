// Run with node android/tools/test-preview.mjs. Test the actual script embedded in the APK.
import {readFileSync} from 'node:fs'
import assert from 'node:assert/strict'
import vm from 'node:vm'

const source = readFileSync(new URL('../app/src/main/java/com/example/carwithin/LanPreviewServer.kt', import.meta.url), 'utf8')
const js = source.split('<script>')[1].split('</script>')[0]
new vm.Script(js)
const document = Object.assign(new EventTarget(),{hidden:false})
const context = vm.createContext({document})
vm.runInContext(js.slice(js.indexOf('function chaseLive'),js.indexOf('followCanvas();')),context)
const ranges = {length:2,start:i=>i===1?8:1,end:i=>i===1?10:3}
function chase(time,first=false) {
  const video = {currentTime:time,playbackRate:1}
  context.chaseLive(video,ranges,first)
  return [video.currentTime, video.playbackRate]
}
assert.deepEqual(chase(9.9,true),[9.8,1])
assert.deepEqual(chase(9.8),[9.8,1])
assert.deepEqual(chase(9.5),[9.5,1.15])
assert.deepEqual(chase(9.1),[9.1,1.5])
assert.deepEqual(chase(7.9),[9.8,1])
assert.deepEqual(chase(11),[9.8,1])
document.hidden=true
assert.deepEqual(chase(2),[2,1])
document.hidden=false
assert.deepEqual(chase(2),[9.8,1])

// A source that opens, appends once, then stalls. Rejoining /avc requests a new keyframe.
let now=0, watchdog, attempts=0, revoked=0
class Source extends EventTarget {
  constructor(){ super(); queueMicrotask(()=>this.dispatchEvent(new Event('sourceopen'))) }
  static isTypeSupported(){ return true }
  addSourceBuffer(){
    const sb = new EventTarget()
    sb.buffered=ranges
    sb.appendBuffer=()=>queueMicrotask(()=>sb.dispatchEvent(new Event('updateend')))
    sb.remove=sb.appendBuffer
    return sb
  }
}
const video=Object.assign(new EventTarget(),{
  currentTime:0, playbackRate:1, removeAttribute(){},load(){},play(){return Promise.resolve()}
})
const fetch=async (path,{signal})=>{
  assert.equal(path,'avc')
  attempts++
  let first=true
  return {ok:true,body:{getReader:()=>({read(){
    if(first){first=false;return Promise.resolve({value:new TextEncoder().encode('42e01eX')})}
    return new Promise((_,reject)=>signal.addEventListener('abort',()=>reject(new Error('aborted'))))
  }})}}
}
const jpeg={hidden:true}
Object.assign(context,{window:context,video,jpeg,fetch,AbortController,MediaSource:Source,ReadableStream,TextDecoder,
  URL:{createObjectURL:()=> 'blob:mock',revokeObjectURL:()=>revoked++},
  performance:{now:()=>now}, setTimeout:(fn,ms)=>{if(ms<1000)queueMicrotask(fn)},clearTimeout(){},
  setInterval:fn=>{watchdog=fn;return 1},clearInterval:()=>{watchdog=null}})
document.hidden=true
const task=context.followCanvas()
await new Promise(resolve=>setImmediate(resolve))
assert.equal(attempts,0)
document.hidden=false
document.dispatchEvent(new Event('visibilitychange'))
for(let i=0;i<3;i++){
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(attempts,i+1)
  watchdog()
  now+=3500
  watchdog()
}
await task
assert.equal(revoked,3)
assert.equal(watchdog,null)
assert.equal(video.playbackRate,1)
assert.equal(jpeg.src,'video')
assert.equal(jpeg.hidden,false)
console.log('PASS: live edge, gap recovery, background tab, three stalled AVC sessions and JPEG fallback')
