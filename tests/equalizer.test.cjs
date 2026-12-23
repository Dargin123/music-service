const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const source = fs.readFileSync(require('node:path').join(__dirname,'../core/static/equalizer.js'),'utf8');

function equalizer(saved=null) {
  const nodes=new Map(), contexts=[], storage={};
  class Element {
    constructor(){this.events={};this.dataset={};this.attributes={};this.children=[];this.hidden=true;}
    addEventListener(name,handler){this.events[name]=handler;}
    setAttribute(name,value){this.attributes[name]=value;}
    append(...children){this.children.push(...children);for(const child of children)if(child.id)nodes.set(child.id,child);}
    emit(name){this.events[name]({target:this});}
    querySelector(){return {focus(){}};}
  }
  const el=id=>{if(!nodes.has(id))nodes.set(id,new Element());return nodes.get(id);};
  const param=()=>({value:0,setTargetAtTime(value){this.value=value;}});
  const node=()=>({connections:[],gain:param(),frequency:param(),Q:param(),threshold:param(),knee:param(),ratio:param(),attack:param(),release:param(),
    connect(target){this.connections.push(target);},disconnect(){this.connections=[];}});
  class AudioContext {
    constructor(){this.currentTime=0;this.sampleRate=48000;this.state='suspended';this.destination={};this.filters=[];this.gains=[];this.media=[];contexts.push(this);}
    createGain(){const item=node();item.gain.value=1;this.gains.push(item);return item;}
    createBiquadFilter(){const item=node();this.filters.push(item);return item;}
    createDynamicsCompressor(){return node();}
    createMediaElementSource(media){assert(!this.media.includes(media),'media source must only be created once');this.media.push(media);return node();}
    resume(){this.state='running';return Promise.resolve();}
  }
  const window={AudioContext};
  vm.runInNewContext(source,{window,document:{getElementById:el,createElement:()=>new Element(),addEventListener(){}},
    localStorage:{getItem:()=>saved,setItem:(key,value)=>{storage[key]=value;}}});
  return {el,contexts,storage,attach:window.MusicEqualizer.attach};
}

test('equalizer routes both audio elements once, applies presets and bypasses when off',()=>{
  const eq=equalizer(), first={},second={};eq.attach(first);eq.attach(first);eq.attach(second);eq.attach(first);
  assert.equal(eq.contexts.length,1);
  const context=eq.contexts[0];
  assert.equal(context.media.length,2);
  assert.equal(context.filters.length,10);
  assert.equal(context.state,'running');
  assert.equal(context.gains[0].connections[0],context.destination);
  eq.el('equalizer-preset-bass').emit('click');
  assert.equal(context.filters[0].gain.value,6);
  assert.equal(context.filters[3].gain.value,2);
  assert.equal(context.gains[0].connections[0],context.filters[0]);
  assert.equal(context.gains.length,1,'no global attenuation stage');
  assert.equal(context.gains[0].gain.value,1,'input gain remains unity');
  eq.el('equalizer-preset-flat').emit('click');
  assert.equal(context.gains[0].connections[0],context.destination);
});

test('custom settings survive preset changes and restore on reload',()=>{
  const eq=equalizer();eq.el('equalizer-band-2').value='7';eq.el('equalizer-band-2').emit('input');
  assert.equal(eq.el('equalizer-preset-custom').attributes['aria-pressed'],'true');
  eq.el('equalizer-preset-rock').emit('click');
  eq.el('equalizer-preset-custom').emit('click');
  assert.equal(eq.el('equalizer-band-2').value,7);
  const restored=equalizer(eq.storage['music-equalizer-v1']);restored.attach({});
  assert.equal(restored.contexts[0].filters[2].gain.value,7);
  restored.el('equalizer-reset').emit('click');
  assert.equal(restored.el('equalizer-toggle').dataset.enabled,'false');
  assert.equal(restored.contexts[0].gains[0].connections[0],restored.contexts[0].destination);
});

test('corrupted saved settings are bounded and invalid JSON uses defaults',()=>{
  const eq=equalizer(JSON.stringify({enabled:true,preset:'custom',custom:[99,-99,'bad',0,0,0,0,0,0,0]}));
  eq.attach({});
  assert.deepEqual(eq.contexts[0].filters.slice(0,3).map(item=>item.gain.value),[12,-12,0]);
  const fallback=equalizer('{broken');fallback.attach({});
  assert.equal(fallback.el('equalizer-toggle').dataset.enabled,'false');
});
