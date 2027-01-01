"""Local text-to-speech workbench fragment; no third-party assets or JS."""
STUDIO_CSS = r"""
[hidden]{display:none!important}
.console-tabs{display:flex;align-items:center;gap:8px;padding:16px 0 0}.console-tabs button{display:flex;align-items:center;gap:8px;border:0;background:transparent;border-radius:11px;padding:10px 16px;color:var(--muted);font-size:14px;font-weight:600}.console-tabs button svg{width:17px;height:17px}.console-tabs button[aria-selected=true]{background:var(--paper);color:var(--ink);box-shadow:0 1px 3px #18271312}.console-tabs button:hover{color:var(--ink)}
.studio-hero{display:flex;align-items:end;justify-content:space-between;gap:20px;padding:31px 0 17px}.studio-hero h1{font-size:clamp(30px,4vw,42px);font-weight:620;line-height:1.25;letter-spacing:-.045em;margin:5px 0 7px}.studio-hero p{margin:0;color:var(--muted)}.studio-local{display:flex;align-items:center;gap:7px;white-space:nowrap;font-size:12px;color:#526653;background:#e7ece5;border:1px solid #dde4da;padding:7px 12px;border-radius:100px}
.studio-workspace{display:grid;grid-template-columns:minmax(0,1.65fr) minmax(280px,1fr);gap:14px;align-items:stretch}.studio-card{background:var(--paper);border:1px solid var(--line);border-radius:var(--radius);padding:23px;min-width:0}.studio-head{display:flex;justify-content:space-between;align-items:center;gap:14px;margin-bottom:14px}.studio-head h2,.studio-history h2{font-size:18px;font-weight:650;margin:0;letter-spacing:-.025em}.studio-head small{color:var(--muted);font-size:12px;font-variant-numeric:tabular-nums}.studio-editor{display:flex;flex-direction:column}.studio-editor textarea{font-size:15px;font-family:inherit;width:100%;min-height:275px;flex:1;resize:vertical;background:#f7f8f5;border:1px solid #e2e7dd;border-radius:14px;padding:16px;color:var(--ink);outline:none;overflow-wrap:anywhere;line-height:1.9}.studio-editor textarea:focus{border-color:#91a28c;box-shadow:0 0 0 3px #edf1ea}.studio-editor textarea::placeholder{color:#939a8f}.studio-editor-foot{display:flex;align-items:center;justify-content:space-between;gap:9px;margin-top:11px}.studio-editor-foot p{margin:0;color:var(--muted);font-size:12px}.studio-flat{border:0;background:transparent;color:#657766;padding:6px;font-size:12px;white-space:nowrap}.studio-flat:hover{color:var(--ink);text-decoration:underline}
.studio-settings{display:flex;flex-direction:column;gap:15px}.studio-field label,.studio-caption{display:flex;align-items:center;justify-content:space-between;gap:8px;color:#727b71;font-size:12px;margin-bottom:6px;font-weight:550}.studio-field select{appearance:auto;display:block;width:100%;min-width:0;height:43px;padding:8px 12px;border:1px solid #dce2d9;border-radius:11px;color:var(--ink);background:#fafbf9}.studio-field input[type=range]{width:100%;margin:8px 0 0;accent-color:#566c57;height:20px}.studio-rate-value{font-variant-numeric:tabular-nums;color:#526653;font-weight:650;white-space:nowrap}.studio-range-heading{display:flex;align-items:center;justify-content:space-between;gap:8px;min-width:0}.studio-range-heading label{margin:0;white-space:nowrap}.studio-value-group{display:flex;align-items:center;gap:3px;flex:0 0 auto;font-size:12px}.studio-reset{display:grid;place-items:center;flex:0 0 30px;width:30px;height:30px;border:0;border-radius:8px;background:transparent;color:#526653;padding:0;cursor:pointer}.studio-reset:hover{background:#edf1eb}.studio-reset:focus-visible{outline:2px solid #91a28c;outline-offset:1px}.studio-reset svg{width:13px;height:13px;fill:none;stroke:currentColor;stroke-width:1.9;stroke-linecap:round;stroke-linejoin:round}.studio-range-hints{display:flex;justify-content:space-between;color:#9a9f96;font-size:11px;line-height:1.2}.studio-format{display:flex;gap:7px}.studio-format label{flex:1;display:flex;justify-content:center;align-items:center;gap:7px;cursor:pointer;border:1px solid #dce2d9;border-radius:10px;padding:9px 10px;font-size:12px;font-weight:650;color:#566657;margin:0}.studio-format label:has(input:checked){background:#edf1eb;border-color:#aab9a8;color:#364c39}.studio-format input{accent-color:#526653;margin:0}.studio-formats-note{font-size:11px;color:var(--muted);margin:6px 0 0}.studio-advanced{border-top:1px solid #e9ebe5;font-size:12px}.studio-advanced summary{padding:8px 0 4px;color:var(--muted);font-weight:500}.studio-advanced summary::after{font-size:16px}.studio-generate{display:flex;align-items:center;justify-content:center;gap:9px;min-height:46px;width:100%;margin-top:auto;border:1px solid #314036;border-radius:12px;background:#314036;color:white;font-size:14px;font-weight:650}.studio-generate svg{width:17px;height:17px}.studio-generate:hover{background:#485c4d}.studio-generate:disabled,.studio button:disabled{opacity:.48;cursor:not-allowed}.studio-notice{min-height:18px;font-size:12px;color:#71806d;margin:4px 0 0}.studio-notice[data-tone=error]{color:var(--bad)}
.studio-run{margin-top:15px}.studio-run-top{display:flex;align-items:start;justify-content:space-between;gap:14px;margin-bottom:11px}.studio-run-top h2{font-size:18px;margin:0 0 4px;font-weight:650;overflow-wrap:anywhere}.studio-run-top p{font-size:12px;color:var(--muted);margin:0}.studio-run-progress{display:flex;align-items:center;gap:14px}.studio-run-progress .meter{flex:1;margin:0;height:8px}.studio-run-progress strong{width:54px;text-align:right;font-size:13px;color:#526653;font-variant-numeric:tabular-nums}.studio-progress-detail{color:var(--muted);font-size:12px;margin:9px 0 0;overflow-wrap:anywhere}.studio-run-actions{display:flex;gap:8px;flex-wrap:wrap;margin-top:15px}.studio-run-actions .btn{min-height:38px;padding:8px 12px;display:inline-flex;gap:7px;font-size:12px;white-space:nowrap;flex:0 0 auto}.studio-run-actions .btn svg{width:16px;height:16px;flex:0 0 16px;fill:none;stroke:currentColor;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round}
.studio-audio{display:flex;align-items:center;gap:15px;background:#f1f3ef;border:1px solid #e5e9e2;padding:12px 18px 12px 12px;border-radius:100px;margin-top:15px;min-height:70px;min-width:0}.studio-play{width:43px;height:43px;flex:0 0 43px;border-radius:50%;display:grid;place-items:center;background:#314036;color:#fff;border:none;transition:background .2s}.studio-play:hover{background:#495c4c}.studio-play svg{width:19px;height:19px;fill:currentColor}.studio-wave{display:flex;align-items:center;gap:3px;height:40px;flex:1;min-width:0;position:relative;cursor:pointer;touch-action:none}.studio-wave span{flex:1;min-width:1px;background:#b9c2b6;border-radius:6px;transition:background .1s}.studio-wave span.played{background:#5d795e}.studio-wave[data-ready=false]{cursor:default;justify-content:center}.studio-wave-note{font-size:12px;color:var(--muted);text-align:center;white-space:normal;margin:0}.studio-times{text-align:right;display:flex;align-items:center;gap:5px;color:#7e887c;font-size:12px;font-variant-numeric:tabular-nums;white-space:nowrap}.studio-times b{font-weight:650;color:#465c48}
.studio-history{margin-top:16px}.studio-history-title{display:flex;align-items:end;justify-content:space-between;gap:12px;margin-bottom:13px}.studio-history-title p{margin:4px 0 0;color:var(--muted);font-size:12px}.studio-history-title .btn{min-height:35px;padding:5px 11px}.studio-history-list{display:flex;flex-direction:column}.studio-history-row{display:grid;grid-template-columns:minmax(0,1.5fr) minmax(145px,1fr) minmax(110px,.65fr) auto;gap:12px;align-items:center;padding:13px 10px;border-top:1px solid #edf0ea;border-radius:0;min-width:0;cursor:pointer}.studio-history-row:hover{background:#f6f8f4}.studio-history-row[data-on=true]{background:#f0f4ed;box-shadow:inset 2px 0 #758c72;border-radius:8px}.studio-history-name{min-width:0;background:transparent;border:0;padding:0;text-align:left;color:var(--ink);font:inherit}.studio-history-name strong{display:block;font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-weight:650}.studio-history-name small,.studio-history-voice small{display:block;font-size:11px;color:var(--muted);margin-top:3px}.studio-history-voice{font-size:12px;color:#5e6b5d;min-width:0;overflow-wrap:anywhere}.studio-history-meta{display:flex;gap:8px;align-items:center;flex-wrap:wrap;font-size:11px;color:var(--muted);font-variant-numeric:tabular-nums}.studio-history-actions{display:flex;align-items:center;gap:6px}.studio-icon-btn{display:grid;place-items:center;width:36px;height:36px;border:1px solid #e0e4dc;border-radius:9px;background:var(--paper);color:#596c5a}.studio-icon-btn:hover{background:#e9eee6}.studio-icon-btn svg{width:16px;height:16px;fill:none;stroke:currentColor;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round}.studio-icon-btn[data-danger=true]:hover{color:#a64d48;background:#f6e9e7}.studio-empty{padding:38px 14px;text-align:center;color:#8c9588;font-size:13px;border:1px dashed #e0e5da;border-radius:12px}
.studio .pill[data-state=waiting]{color:#996e30;background:#f6eee0}.studio .pill[data-state=completed]{color:#4f7553;background:#e8f1e6}.studio .pill[data-state=cancelled]{color:#7d827a;background:#f1f2ef}
@media(max-width:840px){.studio-workspace{grid-template-columns:1fr}.studio-settings{display:grid;grid-template-columns:1fr 1fr;gap:13px}.studio-settings>.studio-head,.studio-settings>.studio-generate,.studio-settings>.studio-notice{grid-column:1/-1}.studio-editor textarea{min-height:245px}.studio-history-row{grid-template-columns:minmax(0,1.3fr) minmax(110px,.9fr) auto}.studio-history-meta{grid-column:2;grid-row:2}.studio-history-actions{grid-column:3;grid-row:1/3}.studio-history-name{grid-row:1/3}.studio-history-voice{grid-column:2}}
@media(max-width:560px){.console-tabs{padding-top:10px;gap:4px}.console-tabs button{padding:9px 12px;font-size:13px}.studio-hero{padding:23px 0 13px;align-items:start;flex-direction:column;gap:8px}.studio-card{padding:16px;border-radius:17px}.studio-workspace{gap:10px}.studio-settings{grid-template-columns:1fr;gap:12px}.studio-editor textarea{min-height:210px;padding:12px}.studio-audio{gap:7px;padding:8px 9px;min-height:58px}.studio-play{width:37px;height:37px;flex-basis:37px}.studio-wave{gap:2px;height:31px}.studio-times{font-size:10px;flex-direction:column;gap:0}.studio-times span[aria-hidden=true]{display:none}.studio-history-row{grid-template-columns:minmax(0,1fr) auto;gap:6px;padding:11px 7px}.studio-history-name{grid-column:1;grid-row:1}.studio-history-voice{grid-column:1;grid-row:2}.studio-history-meta{grid-column:1;grid-row:3}.studio-history-actions{grid-column:2;grid-row:1/4}.studio-history-voice small{display:inline;margin-left:5px}.studio-run-actions{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:7px}.studio-run-actions .btn{width:100%;min-height:40px;padding:7px 8px}.studio-wave span:nth-child(even){display:none}}
@media(max-width:340px){.studio-run-actions{grid-template-columns:1fr}}
"""
STUDIO_TABS = r"""
<nav class="console-tabs" role="tablist" aria-label="电脑语音功能">
<button type="button" id="tabOverview" role="tab" aria-selected="true" aria-controls="overview" tabindex="0"><svg viewBox="0 0 24 24" stroke="currentColor" stroke-width="1.7" fill="none" aria-hidden="true"><rect x="3" y="3" width="7" height="7" rx="1.4"/><rect x="14" y="3" width="7" height="7" rx="1.4"/><rect x="3" y="14" width="7" height="7" rx="1.4"/><rect x="14" y="14" width="7" height="7" rx="1.4"/></svg>运行概览</button>
<button type="button" id="tabStudio" role="tab" aria-selected="false" aria-controls="studio" tabindex="-1"><svg viewBox="0 0 24 24" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" fill="none" aria-hidden="true"><path d="M4 10v4m4-7v10m4-14v18m4-14v10m4-7v4"/></svg>文字转语音</button>
</nav>
"""
STUDIO_HTML = r"""
<section id="studio" class="studio" role="tabpanel" aria-labelledby="tabStudio" hidden>
<div class="studio-hero"><div><div class="eyebrow">TEXT TO SPEECH · 本地工作台</div><h1>文字转语音</h1><p>选择音色、合成文字、试听与保存，均在这台电脑上完成。</p></div><span class="studio-local"><i class="dot"></i>本地工作区</span></div>
<form id="studioForm" class="studio-workspace" autocomplete="off">
<section class="studio-card studio-editor" aria-labelledby="studioTextTitle"><div class="studio-head"><h2 id="studioTextTitle">输入文字</h2><small><span id="studioChars">0</span> / <span id="studioMaxChars">—</span> 字</small></div>
<textarea id="studioText" aria-label="要转换为语音的文字" placeholder="在这里输入要合成的文字……" spellcheck="false" autocomplete="off"></textarea><div class="studio-editor-foot"><p>支持长文本分段，生成完成后可保存音频。</p><button class="studio-flat" id="studioClearText" type="button">清空文字</button></div></section>
<section class="studio-card studio-settings" aria-labelledby="studioSettingsTitle"><div class="studio-head" style="margin-bottom:0"><h2 id="studioSettingsTitle">声音设置</h2><small id="studioEngineCount">加载模型…</small></div>
<div class="studio-field"><label for="studioEngine">合成模型</label><select id="studioEngine" required aria-label="合成模型"><option value="">等待电脑目录</option></select></div>
<div class="studio-field"><label for="studioVoice">朗读音色</label><select id="studioVoice" required aria-label="朗读音色"><option value="">请先选择模型</option></select></div>
<div class="studio-field"><div class="studio-range-heading"><label for="studioRate">语速</label><div class="studio-value-group"><span class="studio-rate-value" id="studioRateValue">1.00×</span><button type="button" id="studioResetRate" class="studio-reset" aria-label="恢复默认语速" title="恢复默认语速"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 10a8 8 0 1 1 2.5 8M4 4v6h6"/></svg></button></div></div><input id="studioRate" type="range" min=".5" max="2.5" value="1" step=".05"><div class="studio-range-hints"><span>慢</span><span>正常</span><span>快</span></div></div>
<div class="studio-field"><span class="studio-caption">输出格式</span><div class="studio-format" id="studioFormats" role="radiogroup" aria-label="输出格式"><label><input type="radio" name="studioFormat" value="wav" checked> WAV</label></div><p class="studio-formats-note" id="studioFormatNote">无损 PCM 音频</p></div>
<details class="studio-advanced"><summary>高级参数</summary><div class="studio-field"><div class="studio-range-heading"><label for="studioPitch">音高</label><div class="studio-value-group"><span class="studio-rate-value" id="studioPitchValue">1.00×</span><button type="button" id="studioResetPitch" class="studio-reset" aria-label="恢复默认音高" title="恢复默认音高"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 10a8 8 0 1 1 2.5 8M4 4v6h6"/></svg></button></div></div><input id="studioPitch" type="range" min=".5" max="2" step=".05" value="1"></div></details>
<button id="studioGenerate" class="studio-generate" type="submit" disabled><svg viewBox="0 0 24 24" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" fill="none" aria-hidden="true"><path d="M4 10v4m4-7v10m4-14v18m4-14v10m4-7v4"/></svg>生成语音</button><p class="studio-notice" id="studioNotice" role="status" aria-live="polite">正在连接本地工作台…</p></section></form>
<section id="studioCurrent" class="studio-card studio-run" aria-labelledby="studioRunTitle" hidden><div class="studio-run-top"><div><h2 id="studioRunTitle">合成任务</h2><p id="studioRunParams"></p></div><span class="pill" id="studioRunStatus" data-state="queued">排队中</span></div>
<div class="studio-run-progress"><div class="meter" id="studioProgress" role="progressbar" aria-label="合成进度" aria-valuemin="0" aria-valuemax="100"><div id="studioProgressBar"></div></div><strong id="studioPercent">—</strong></div><p class="studio-progress-detail" id="studioProgressDetail" role="status"></p>
<div class="studio-audio" id="studioAudioCapsule" hidden><button id="studioPlay" class="studio-play" type="button" aria-label="播放音频" disabled><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5v14l12-7z"/></svg></button><div class="studio-wave" id="studioWave" role="slider" tabindex="0" aria-label="音频播放进度" aria-valuemin="0" aria-valuemax="0" aria-valuenow="0" data-ready="false"><p class="studio-wave-note">音频未加载</p></div><div class="studio-times"><b id="studioElapsed">00:00</b><span aria-hidden="true">/</span><span id="studioDuration">00:00</span></div><audio id="studioAudio" preload="metadata" hidden></audio></div>
<div class="studio-run-actions" id="studioRunActions"></div><p class="studio-notice" id="studioRunNotice" aria-live="polite"></p></section>
<section class="studio-card studio-history" aria-labelledby="studioHistoryTitle"><div class="studio-history-title"><div><h2 id="studioHistoryTitle">历史任务</h2><p>合成结果保存在电脑本地，可恢复文字和参数。</p></div><button class="btn" id="studioRefresh" type="button">刷新</button></div><div id="studioHistoryList" class="studio-history-list"><div class="studio-empty">正在读取历史任务…</div></div><p class="studio-notice" id="studioHistoryNotice" role="status"></p></section>
</section>
"""
# Real waveform from the file, not synthesized bar patterns. Sample bounded real PCM
# points per bin; fallback is an honest no-waveform message rather than fake bars.
STUDIO_WAVEFORM_JS = r"""
function waveformFromWav(buffer, count=72){
 const d=new DataView(buffer), tag=o=>o+4<=d.byteLength?String.fromCharCode(d.getUint8(o),d.getUint8(o+1),d.getUint8(o+2),d.getUint8(o+3)):"";
 if(d.byteLength<44||tag(0)!=="RIFF"||tag(8)!=="WAVE")return null;
 let fmt=null,start=-1,bytes=0;
 for(let o=12;o+8<=d.byteLength;){
  const kind=tag(o),n=d.getUint32(o+4,true),p=o+8;
  if(n>d.byteLength-p)return null;
  if(kind==="fmt "&&n>=16)fmt={type:d.getUint16(p,true),channels:d.getUint16(p+2,true),rate:d.getUint32(p+4,true),align:d.getUint16(p+12,true),bits:d.getUint16(p+14,true)};
  if(kind==="data"&&start<0){start=p;bytes=n}
  o=p+n+(n%2);
 }
 if(!fmt||start<0||fmt.channels<1||fmt.channels>16||fmt.rate<1||![8,16,24,32].includes(fmt.bits)||![1,3].includes(fmt.type)||(fmt.type===3&&fmt.bits!==32))return null;
 const sampleBytes=fmt.bits/8;
 if(fmt.align<sampleBytes*fmt.channels)return null;
 const frames=Math.floor(bytes/fmt.align);if(frames<1)return null;
 const sample=p=>{
  if(fmt.type===3)return d.getFloat32(p,true);
  if(fmt.bits===8)return (d.getUint8(p)-128)/128;
  if(fmt.bits===16)return d.getInt16(p,true)/32768;
  if(fmt.bits===24){let v=d.getUint8(p)|(d.getUint8(p+1)<<8)|(d.getUint8(p+2)<<16);if(v&0x800000)v-=0x1000000;return v/8388608}
  return d.getInt32(p,true)/2147483648
 };
 const bars=[];const bins=Math.max(1,Math.min(160,Math.min(frames,count)));
 for(let k=0;k<bins;k++){
  const a=Math.floor(k*frames/bins),b=Math.max(a+1,Math.floor((k+1)*frames/bins)),step=Math.max(1,Math.floor((b-a)/512));let peak=0;
  for(let frame=a;frame<b;frame+=step)for(let ch=0;ch<fmt.channels;ch++){const v=Math.abs(sample(start+frame*fmt.align+ch*sampleBytes));if(Number.isFinite(v))peak=Math.max(peak,Math.min(1,v))}
  bars.push(peak);
 }
 return {bars,duration:frames/fmt.rate};
}
"""

STUDIO_JS = r"""
(function(){
"use strict";
const $=id=>document.getElementById(id),audio=$("studioAudio");
const jobNames={queued:"排队中",running:"正在合成",waiting:"等待资源",cancelled:"已取消",failed:"失败",completed:"已完成"};
const waitNames={breeze_busy:"鲸鲸正在合成，听书优先",ram_low_start:"等待可用内存达到模型启动要求",ram_low_runtime:"内存不足，已安全暂停",gpu_busy:"GPU 正忙",lease_busy:"本地模型正在服务其他任务",service_closing:"服务正在退出",synthesis_failed:"合成失败，可重试",waiting:"等待资源"};
const paths={play:"M8 5v14l12-7z",pause:"M8 5v14M16 5v14",restore:"M4 9h11a5 5 0 0 1 0 10H9M4 9l5-5M4 9l5 5",download:"M12 3v12m-5-5 5 5 5-5M4 17v4h16v-4",delete:"M3 6h18M8 6V3h8v3M6 6l1 15h10l1-15M10 10v7m4-7v7",retry:"M20 11a8 8 0 1 0-2 7M20 4v7h-7",close:"M6 6l12 12M18 6 6 18"};
let active=false,caps=null,capsOnline=false,capSignature="",capCheckedAt=0,listEpoch=0,jobs=[],selectedId=null,notice="",historySignature="",actionSignature="",listBusy=false,capBusy=false,busy=false;
let audioId=null,audioURL=null,audioLoading=false,audioGeneration=0,audioRequestAbort=null,audioAttemptedId=null,waveData=null,dragging=false,playWhenReady=false;
let refreshTimer=null;
const text=$("studioText"),engine=$("studioEngine"),voice=$("studioVoice"),rate=$("studioRate"),pitch=$("studioPitch"),generate=$("studioGenerate");
const validId=id=>typeof id==="string"&&/^[a-f0-9]{32}$/.test(id);
const selectedJob=()=>jobs.find(j=>j.id===selectedId)||null;
const display=(value,fallback="—")=>typeof value==="string"&&value.trim()?value:fallback;
const numeric=value=>typeof value==="number"&&Number.isFinite(value)?value:null;
const activeStatus=s=>["queued","running","waiting"].includes(s);
function say(id,message,tone=""){const node=$(id);node.textContent=message||"";node.dataset.tone=tone}
function icon(name){
 const ns="http://www.w3.org/2000/svg",svg=document.createElementNS(ns,"svg"),path=document.createElementNS(ns,"path");
 svg.setAttribute("viewBox","0 0 24 24");svg.setAttribute("aria-hidden","true");path.setAttribute("d",paths[name]||paths.play);svg.append(path);return svg;
}
function button(label,act,kind,small=false){
 const b=document.createElement("button");b.type="button";b.className=small?"studio-icon-btn":"btn";b.title=label;b.setAttribute("aria-label",label);
 if(kind)b.append(icon(kind));
 if(!small)b.append(document.createTextNode(label));
 b.addEventListener("click",e=>{e.stopPropagation();act()});return b;
}
function node(tag,cls,content){
 const n=document.createElement(tag);if(cls)n.className=cls;if(content!==undefined)n.textContent=content;return n;
}
function timeLabel(v){
 if(!Number.isFinite(v)||v<0)return "00:00";
 const sec=Math.floor(v),hours=Math.floor(sec/3600),mins=Math.floor(sec/60)%60;
 return (hours?String(hours)+":":"")+String(mins).padStart(2,"0")+":"+String(sec%60).padStart(2,"0");
}
function dateLabel(raw){
 const d=new Date(typeof raw==="number"&&raw<1e11?raw*1000:raw);
 if(!Number.isFinite(d.getTime()))return "时间未知";
 return d.toLocaleString("zh-CN",{month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",hour12:false});
}
async function request(action,{body=null,blob=false,signal=null}={}){
 const method=body===null?"GET":"POST";
 const controller=new AbortController(),cancel=()=>controller.abort();
 if(signal){if(signal.aborted)cancel();else signal.addEventListener("abort",cancel,{once:true})}
 const timeout=setTimeout(cancel,blob?120000:18000);
 const opts={method,cache:"no-store",credentials:"same-origin",signal:controller.signal,headers:{"X-InkReader-Console":csrf,"X-InkReader-Session":tabId}};
 if(body!==null){opts.headers["Content-Type"]="application/json";opts.body=JSON.stringify(body)}
 try{
  let r=await fetch("/local/studio/"+action,opts);
  if(r.status===403&&!closing){
   await pulse();opts.headers["X-InkReader-Session"]=tabId;
   r=await fetch("/local/studio/"+action,opts);
  }
  if(!r.ok){
   let msg="请求失败（"+r.status+"）";
   try{const x=await r.json();if(typeof x.error==="string"&&x.error)msg=x.error}catch(e){}
   if(r.status===404&&action==="capabilities")msg="当前电脑服务尚未提供文字转语音，请更新后重试";
   const err=Error(msg);err.httpStatus=r.status;throw err;
  }
  if(blob){
   const b=await r.blob(),type=(r.headers.get("Content-Type")||b.type||"").toLowerCase();
   if(!b.size||!type.startsWith("audio/"))throw Error("电脑未返回有效音频");
   return b;
  }
  return await r.json();
 }catch(e){
  if(e.name==="AbortError")throw Error(signal?.aborted?"已取消读取":"电脑连接超时，请稍后重试");
  throw e;
 }finally{clearTimeout(timeout);if(signal)signal.removeEventListener("abort",cancel)}
}
function models(){return caps&&Array.isArray(caps.engines)?caps.engines.filter(e=>typeof e.id==="string"&&Array.isArray(e.voices)&&e.voices.length):[]}
function modelInfo(id){return models().find(e=>e.id===id)||null}
function voiceInfo(e,id){return e&&e.voices.find(v=>v.id===id)||null}
function labelEngine(id){const e=modelInfo(id);return e?display(e.label,id):display(id)}
function labelVoice(e,id){const v=voiceInfo(modelInfo(e),id);return v?display(v.label,id):display(id)}
function option(parent,value,label){const o=node("option","",label);o.value=value;parent.append(o)}
function updateVoice(old=null){
 const e=modelInfo(engine.value);voice.replaceChildren();
 if(e){for(const v of e.voices){if(typeof v.id!=="string")continue;const g=v.gender==="male"?" · 男声":v.gender==="female"?" · 女声":"";option(voice,v.id,display(v.label,v.id)+g)}}
 if(!voice.options.length)option(voice,"","无可用音色");
 if(old!==null&&old!==""){
  if(Array.from(voice.options).some(o=>o.value===old))voice.value=old;
  else {option(voice,"","原音色不可用，请重新选择");voice.value=""}
 }
 voice.disabled=!e||!e.voices.length;updateForm();
}
function rateLimits(input,lim){
 if(!lim||!Number.isFinite(lim.min)||!Number.isFinite(lim.max)||lim.min>lim.max)return;
 input.min=lim.min;input.max=lim.max;const current=Number(input.value);input.value=String(Math.max(lim.min,Math.min(lim.max,current)));
}
function checkedFormat(){return document.querySelector('input[name="studioFormat"]:checked')?.value||""}
function formats(){
 return caps&&Array.isArray(caps.formats)?caps.formats.filter(f=>f==="wav"||f==="mp3"):[];
}
function renderCaps(){
 const oldEngine=engine.value,oldVoice=voice.value,oldFormat=checkedFormat(),m=models(),fmt=formats();
 engine.replaceChildren();
 if(!m.length)option(engine,"","暂无可用模型");
 else{
  for(const item of m)option(engine,item.id,display(item.label,item.id));
  if(m.some(e=>e.id===oldEngine))engine.value=oldEngine;
  else if(oldEngine){option(engine,"","原模型不可用，请重新选择");engine.value=""}
 }
 engine.disabled=!m.length;updateVoice(oldEngine===engine.value?oldVoice:null);
 rateLimits(rate,caps.rate);rateLimits(pitch,caps.pitch);
 const list=$("studioFormats");list.replaceChildren();
 for(const f of fmt){
  const l=node("label"),input=node("input");input.type="radio";input.name="studioFormat";input.value=f;input.checked=f===(fmt.includes(oldFormat)?oldFormat:fmt[0]);input.addEventListener("change",updateForm);l.append(input,document.createTextNode(f.toUpperCase()));list.append(l);
 }
 if(!fmt.length)list.append(node("span","micro","目前未提供输出格式"));
 $("studioFormatNote").textContent=fmt.includes("mp3")?"WAV 无损；MP3 使用电脑端真实编码":"当前电脑仅提供 WAV 无损音频";
 $("studioEngineCount").textContent=m.length?m.length+" 个可用模型":"暂无模型";
 updateForm();
}
function maxChars(){const n=Number(caps?.limits?.maxChars);return Number.isFinite(n)&&n>0?Math.floor(n):0}
function updateForm(){
 const n=Array.from(text.value).length,limit=maxChars();
 $("studioChars").textContent=n.toLocaleString("zh-CN");$("studioMaxChars").textContent=limit?limit.toLocaleString("zh-CN"):"—";
 $("studioChars").style.color=limit&&n>limit?"var(--bad)":"";
 $("studioRateValue").textContent=Number(rate.value).toFixed(2)+"×";$("studioPitchValue").textContent=Number(pitch.value).toFixed(2)+"×";
 generate.disabled=busy||!capsOnline||!caps||!text.value.trim()||!limit||n>limit||!voiceInfo(modelInfo(engine.value),voice.value)||!formats().includes(checkedFormat());
}
async function getCaps(force=false){
 if(capBusy||(!force&&caps))return;
 capBusy=true;try{
  const next=await request("capabilities"),signature=JSON.stringify(next),wasOnline=capsOnline;
  caps=next;capsOnline=true;
  if(capSignature!==signature){
   capSignature=signature;renderCaps();
   if(!busy)say("studioNotice",!models().length?"电脑目前没有可用的合成模型":!voice.value?"原模型或音色不可用，请重新选择":"选择模型和音色后即可生成")
  }else{updateForm();if(!wasOnline&&!busy)say("studioNotice","电脑工作台连接已恢复")}
 }
 catch(e){capsOnline=false;say("studioNotice",e.message||"连接电脑工作台失败","error");updateForm()}
 finally{capBusy=false;capCheckedAt=Date.now()}
}
function parameters(job){return labelEngine(job.engine)+" · "+labelVoice(job.engine,job.voice)+" · "+(numeric(job.rate)===null?"—":Number(job.rate).toFixed(2)+"×")+" · "+display(job.format,"wav").toUpperCase()}
function progress(job){
 const n=numeric(job.progressPercent);
 if(n!==null)return Math.max(0,Math.min(100,n));
 const a=numeric(job.completedChunks),b=numeric(job.totalChunks);
 return a!==null&&b!==null&&b>0?Math.max(0,Math.min(100,a/b*100)):null;
}
function applyProgress(job){
 const value=progress(job),done=numeric(job.completedChunks),total=numeric(job.totalChunks),p=$("studioProgress");
 $("studioProgressBar").style.width=(value===null?0:value)+"%";$("studioPercent").textContent=value===null?"—":Math.floor(value)+"%";
 if(value===null)p.removeAttribute("aria-valuenow");else p.setAttribute("aria-valuenow",String(Math.floor(value)));
 const detail=[];
 if(done!==null&&total!==null)detail.push("已完成 "+done+" / "+total+" 个片段");
 if(job.status==="waiting"&&job.waitingReason)detail.push(waitNames[job.waitingReason]||display(job.waitingReason));
 if(job.error)detail.push(display(job.error));
 if(job.status==="completed"&&numeric(job.durationSeconds)!==null)detail.push("音频时长 "+timeLabel(job.durationSeconds));
 $("studioProgressDetail").textContent=detail.join(" · ")||jobNames[job.status]||"等待电脑状态";
}
function outputFormats(job){
 const available=Array.isArray(job.outputFormats)?job.outputFormats:[];
 return ["wav","mp3"].filter(f=>f==="wav"?job.audioAvailable&&(available.length===0||available.includes("wav")):job.mp3Available&&(available.length===0||available.includes("mp3")));
}
function releaseAudio(){
 audioGeneration++;if(audioRequestAbort){audioRequestAbort.abort();audioRequestAbort=null}audio.pause();audio.removeAttribute("src");audio.load();
 if(audioURL){URL.revokeObjectURL(audioURL);audioURL=null}
 audioId=null;audioLoading=false;audioAttemptedId=null;waveData=null;playWhenReady=false;
 resetWave("音频未加载");updateAudioControls();
}
function resetWave(label){
 const w=$("studioWave");w.replaceChildren(node("p","studio-wave-note",label));w.dataset.ready="false";w.setAttribute("aria-valuemax","0");w.setAttribute("aria-valuenow","0");
}
function renderWave(data){
 const w=$("studioWave");w.replaceChildren();
 if(!data||!data.bars.length){resetWave("音频已加载，无法显示 PCM 波形");return}
 const max=Math.max(...data.bars,0.00001);
 for(const peak of data.bars){const bar=node("span");bar.style.height=String(Math.max(2,Math.min(100,peak/max*100)))+"%";w.append(bar)}
 w.dataset.ready="true";updateAudioControls();
}
function updateAudioControls(){
 const j=selectedJob(),has=audioId&&audioURL&&j&&j.id===audioId;
 const total=has&&Number.isFinite(audio.duration)?audio.duration:(has&&waveData?waveData.duration:j&&numeric(j.durationSeconds)!==null?j.durationSeconds:0);
 const current=has&&Number.isFinite(audio.currentTime)?Math.min(total,audio.currentTime):0;
 $("studioElapsed").textContent=timeLabel(current);$("studioDuration").textContent=timeLabel(total);
 const w=$("studioWave"),f=total>0?current/total:0,bars=Array.from(w.querySelectorAll("span"));
 bars.forEach((bar,i)=>bar.classList.toggle("played",(i+.5)/bars.length<=f));
 w.setAttribute("aria-disabled",String(!has||audio.readyState<1));w.setAttribute("aria-valuemax",String(Math.round(total)));w.setAttribute("aria-valuenow",String(Math.round(current)));w.setAttribute("aria-valuetext",timeLabel(current)+" / "+timeLabel(total));
 const play=$("studioPlay"),playing=has&&!audio.paused;
 play.disabled=audioLoading||!(j&&j.audioAvailable);play.setAttribute("aria-label",playing?"暂停音频":"播放音频");
 // Only the icon changes: the visible button remains focused.
 play.querySelector("path").setAttribute("d",playing?"M7 5h4v14H7z M15 5h4v14h-4z":"M8 5v14l12-7z");
}
function playLoaded(){audio.play().catch(()=>say("studioRunNotice","音频已就绪，请再点击播放"))}
async function loadAudio(id,play=false){
 if(audioURL&&audioId===id){if(play)playLoaded();return}
 if(!validId(id)||selectedId!==id)return;
 if(audioLoading){if(play)playWhenReady=true;return}
 releaseAudio();const gen=audioGeneration,controller=new AbortController();audioRequestAbort=controller;audioAttemptedId=id;audioLoading=true;playWhenReady=play;resetWave("正在读取真实音频…");say("studioRunNotice","正在加载音频");updateAudioControls();
 try{
  const b=await request("audio?id="+encodeURIComponent(id)+"&format=wav",{blob:true,signal:controller.signal});
  if(gen!==audioGeneration||selectedId!==id)return;
  audioURL=URL.createObjectURL(b);audioId=id;audio.src=audioURL;audio.load();
  if(playWhenReady&&active){playWhenReady=false;playLoaded()}
  // Keep the playback URL even when a very large file is not duplicated for waveform analysis.
  let data=null;
  if(b.size<=96*1024*1024){
   try{data=waveformFromWav(await b.arrayBuffer())}catch(e){}
  }
  if(gen!==audioGeneration||selectedId!==id)return;
  waveData=data;renderWave(data);say("studioRunNotice",data?"":b.size>96*1024*1024?"音频文件较大，已准备播放；未额外生成波形":"音频可播放；当前格式未返回可解析 PCM 波形");
 }catch(e){if(gen===audioGeneration){resetWave("音频读取失败");say("studioRunNotice",e.message||"读取音频失败","error")}}
 finally{if(gen===audioGeneration){audioRequestAbort=null;audioLoading=false;updateAudioControls()}}
}
function seekByClientX(x){
 const j=selectedJob();if(!j||audioId!==j.id||!Number.isFinite(audio.duration)||audio.duration<=0||audio.readyState<1)return;
 const rect=$("studioWave").getBoundingClientRect();if(!rect.width)return;
 audio.currentTime=Math.max(0,Math.min(audio.duration,(x-rect.left)/rect.width*audio.duration));updateAudioControls();
}
const wave=$("studioWave");
wave.addEventListener("pointerdown",e=>{if(audioId!==selectedId||audio.readyState<1)return;dragging=true;wave.setPointerCapture(e.pointerId);seekByClientX(e.clientX)});
wave.addEventListener("pointermove",e=>{if(dragging)seekByClientX(e.clientX)});
wave.addEventListener("pointerup",e=>{dragging=false;if(wave.hasPointerCapture(e.pointerId))wave.releasePointerCapture(e.pointerId)});
wave.addEventListener("pointercancel",()=>{dragging=false});wave.addEventListener("lostpointercapture",()=>{dragging=false});
wave.addEventListener("keydown",e=>{
 if(audioId!==selectedId||!Number.isFinite(audio.duration)||audio.readyState<1)return;
 let t=audio.currentTime;
 if(e.key==="ArrowRight"||e.key==="ArrowUp")t+=5;else if(e.key==="ArrowLeft"||e.key==="ArrowDown")t-=5;else if(e.key==="Home")t=0;else if(e.key==="End")t=audio.duration;else return;
 e.preventDefault();audio.currentTime=Math.max(0,Math.min(audio.duration,t));updateAudioControls();
});
for(const name of ["loadedmetadata","durationchange","timeupdate","play","pause","ended","seeked"])audio.addEventListener(name,updateAudioControls);
audio.addEventListener("error",()=>{if(audioURL)say("studioRunNotice","浏览器无法播放该音频，可尝试下载 WAV","error");updateAudioControls()});
$("studioPlay").addEventListener("click",()=>{const j=selectedJob();if(!j?.audioAvailable)return;if(audioId!==j.id||!audioURL)loadAudio(j.id,true);else if(audio.paused)playLoaded();else audio.pause()});
async function download(job,format){
 if(!job||!outputFormats(job).includes(format))return;
 say("studioRunNotice","正在获取 "+format.toUpperCase()+" 文件…");
 try{
  const b=await request("audio?id="+encodeURIComponent(job.id)+"&format="+format,{blob:true});
  const url=URL.createObjectURL(b),a=node("a");a.href=url;a.download="墨阅-语音-"+job.id.slice(0,8)+"."+format;
  document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),20000);
  say("studioRunNotice",format.toUpperCase()+" 下载已触发");
 }catch(e){say("studioRunNotice",e.message||"下载失败","error")}
}
async function applyJobAction(op,job){
 if(busy||!validId(job?.id))return;
 if(op==="delete"&&!confirm("删除这条任务及电脑上的合成结果？"))return;
 busy=true;updateForm();
 try{
  const response=await request(op,{body:{id:job.id}});
  listEpoch++;
  if(op==="delete"){jobs=jobs.filter(j=>j.id!==job.id);if(selectedId===job.id){selectedId=null;releaseAudio()}}
  else if(response?.job)mergeJob(response.job);
  renderHistory(true);renderCurrent();
  say("studioHistoryNotice",op==="delete"?"已删除任务":op==="cancel"?"已请求取消":"已请求继续合成");
  await refreshHistory();
 }catch(e){say("studioHistoryNotice",e.message||"操作失败","error")}
 finally{busy=false;updateForm();renderCurrent()}
}
function mergeJob(job){
 if(!job||!validId(job.id))return;
 const idx=jobs.findIndex(x=>x.id===job.id);
 if(idx<0)jobs.unshift(job);else jobs[idx]=job;
}
function renderCurrent(play=false){
 const j=selectedJob(),section=$("studioCurrent"),actions=$("studioRunActions");
 section.hidden=!j;if(!j)return;
 $("studioRunTitle").textContent=display(j.title,"合成任务");$("studioRunParams").textContent=parameters(j);
 const status=$("studioRunStatus");status.textContent=jobNames[j.status]||"待确认";status.dataset.state=j.status;
 applyProgress(j);
 $("studioAudioCapsule").hidden=!j.audioAvailable;
 const nextSignature=JSON.stringify([j.id,j.status,j.audioAvailable,j.mp3Available,outputFormats(j),busy]);
 if(actionSignature!==nextSignature){
  actionSignature=nextSignature;
  actions.replaceChildren();
  const add=(label,act,k)=>{const b=button(label,act,k);b.disabled=busy;actions.append(b)};
  if(activeStatus(j.status))add("取消任务",()=>applyJobAction("cancel",j),"close");
  if(["failed","cancelled"].includes(j.status))add("继续 / 重试",()=>applyJobAction("resume",j),"retry");
  if(j.audioAvailable){for(const f of outputFormats(j))add("下载 "+f.toUpperCase(),()=>download(j,f),"download")}
  add("恢复文字与参数",()=>restore(j,false),"restore");
  if(!activeStatus(j.status))add("重新生成",()=>restore(j,true),"retry");
  if(!activeStatus(j.status)){const del=button("删除",()=>applyJobAction("delete",j),"delete");del.classList.add("danger");del.disabled=busy;actions.append(del)}
 }
 updateAudioControls();
 if(j.audioAvailable&&audioId!==j.id&&audioAttemptedId!==j.id&&!audioLoading)loadAudio(j.id,play);
 else if(play&&j.audioAvailable){if(audioId===j.id&&audioURL)playLoaded();else loadAudio(j.id,true)}
}
function selectJob(id,play=false){
 if(!validId(id))return;
 const changed=selectedId!==id;if(changed){releaseAudio();selectedId=id;say("studioRunNotice","")}
 renderHistory(true);renderCurrent(play);
}
async function refreshHistory(force=false){
 if(listBusy||(!active&&!force)||document.hidden)return;
 listBusy=true;const epoch=listEpoch;
 try{
  const result=await request("list");
  if(epoch!==listEpoch)return;
  if(!Array.isArray(result.jobs))throw Error("电脑返回的任务列表无效");
  jobs=result.jobs.filter(j=>j&&validId(j.id)).sort((a,b)=>new Date(b.createdAt).getTime()-new Date(a.createdAt).getTime());
  if(selectedId&&!jobs.some(j=>j.id===selectedId)){selectedId=null;releaseAudio()}
  renderHistory();renderCurrent();
  const skipped=result.unavailable||[];
  say("studioHistoryNotice",skipped.length?"以下本机任务暂时无法读取或清理，请检查磁盘并刷新："+skipped.join("、"):"");
 }catch(e){say("studioHistoryNotice",e.message||"历史任务暂时无法读取","error")}
 finally{listBusy=false}
}
function renderHistory(force=false){
 const signature=JSON.stringify(jobs);
 if(!force&&historySignature===signature)return;historySignature=signature;
 const list=$("studioHistoryList");list.replaceChildren();
 if(!jobs.length){list.append(node("div","studio-empty","尚无合成任务。输入文字即可创建第一条语音。"));return}
 for(const j of jobs){
  const row=node("div","studio-history-row");row.dataset.on=String(selectedId===j.id);row.addEventListener("click",()=>selectJob(j.id));
  const name=node("button","studio-history-name");name.type="button";name.append(node("strong","",display(j.title,"合成任务")),node("small","",dateLabel(j.createdAt)+" · "+(numeric(j.chars)??"—")+" 字"));
  name.title="查看任务 "+display(j.title,"合成任务");name.addEventListener("click",e=>{e.stopPropagation();selectJob(j.id)});
  const v=node("div","studio-history-voice",labelEngine(j.engine));v.append(node("small","",labelVoice(j.engine,j.voice)));
  const meta=node("div","studio-history-meta"),pill=node("span","pill",jobNames[j.status]||"待确认");pill.dataset.state=j.status;
  const value=progress(j);meta.append(pill,node("span","",numeric(j.durationSeconds)!==null?timeLabel(j.durationSeconds):value!==null?Math.floor(value)+"%":"—"));
  const controls=node("div","studio-history-actions");
  if(j.audioAvailable)controls.append(button("试听任务声音",()=>selectJob(j.id,true),"play",true));
  controls.append(button("恢复文字与参数",()=>restore(j,false),"restore",true));
  if(!activeStatus(j.status)){const d=button("删除任务",()=>applyJobAction("delete",j),"delete",true);d.dataset.danger="true";controls.append(d)}
  row.append(name,v,meta,controls);list.append(row);
 }
}
function setExactValue(select,value){
 if(typeof value==="string"&&Array.from(select.options).some(o=>o.value===value)){select.value=value;return true}
 select.value="";return false;
}
async function restore(job,regenerate){
 if(!job||busy)return;
 busy=true;updateForm();say("studioNotice","正在读取历史文字…");
 try{
  const result=await request("detail?id="+encodeURIComponent(job.id)),j=result.job;
  if(!j||typeof j.text!=="string")throw Error("原文字不可用");
  text.value=j.text;
  if(!caps)await getCaps(true);
  const e=setExactValue(engine,j.engine);updateVoice(e?j.voice:null);
  const v=e&&setExactValue(voice,j.voice);
  const validNumbers=Number.isFinite(j.rate)&&Number.isFinite(j.pitch)&&j.rate>=Number(rate.min)&&j.rate<=Number(rate.max)&&j.pitch>=Number(pitch.min)&&j.pitch<=Number(pitch.max);
  if(validNumbers){rate.value=String(j.rate);pitch.value=String(j.pitch)}
  const format=["wav","mp3"].includes(j.format)?document.querySelector('input[name="studioFormat"][value="'+j.format+'"]'):null;if(format)format.checked=true;
  updateForm();text.focus({preventScroll:true});
  if(!e||!v||!format||!validNumbers){say("studioNotice","原文字已恢复，但部分原模型、音色或参数不再可用，请重新选择。","error");return}
  say("studioNotice","文字、模型、音色与参数已恢复");
  if(regenerate){busy=false;updateForm();await create()}
 }catch(e){say("studioNotice",e.message||"恢复失败","error")}
 finally{busy=false;updateForm()}
}
async function create(){
 if(busy||generate.disabled)return;
 const payload={text:text.value,engine:engine.value,voice:voice.value,rate:Number(rate.value),pitch:Number(pitch.value),format:checkedFormat()};
 busy=true;updateForm();say("studioNotice","正在提交合成任务…");
 try{
  const result=await request("create",{body:payload});
  if(!validId(result?.job?.id))throw Error("电脑未返回有效任务");
  listEpoch++;mergeJob(result.job);selectJob(result.job.id);say("studioNotice","任务已创建，进度将在下方更新");await refreshHistory();
 }catch(e){say("studioNotice",e.message||"创建任务失败","error")}
 finally{busy=false;updateForm();renderCurrent()}
}
$("studioForm").addEventListener("submit",e=>{e.preventDefault();create()});
$("studioClearText").addEventListener("click",()=>{text.value="";updateForm();text.focus()});
engine.addEventListener("change",()=>updateVoice());voice.addEventListener("change",updateForm);text.addEventListener("input",updateForm);rate.addEventListener("input",updateForm);pitch.addEventListener("input",updateForm);
$("studioResetRate").addEventListener("click",()=>{rate.value=rate.defaultValue;updateForm()});
$("studioResetPitch").addEventListener("click",()=>{pitch.value=pitch.defaultValue;updateForm()});
$("studioRefresh").addEventListener("click",async()=>{await getCaps(true);await refreshHistory(true)});
function showTab(studio){
 active=studio;
 $("overview").hidden=studio;$("studio").hidden=!studio;
 for(const [id,on] of [["tabOverview",!studio],["tabStudio",studio]]){const b=$(id);b.setAttribute("aria-selected",String(on));b.tabIndex=on?0:-1}
 if(studio){hide();say("pairMessage","");getCaps(true);refreshHistory(true)}
 else {playWhenReady=false;audio.pause()}
}
$("tabOverview").addEventListener("click",()=>showTab(false));$("tabStudio").addEventListener("click",()=>showTab(true));
for(const id of ["tabOverview","tabStudio"])$(id).addEventListener("keydown",e=>{if(["ArrowRight","ArrowLeft","Home","End"].includes(e.key)){e.preventDefault();const show=e.key==="End"||e.key!=="Home"&&id==="tabOverview";showTab(show);$(show?"tabStudio":"tabOverview").focus()}});
function refreshTick(){if(active&&!closing&&!document.hidden){refreshHistory();if(Date.now()-capCheckedAt>=15000)getCaps(true)}}
refreshTimer=setInterval(refreshTick,2000);
document.addEventListener("visibilitychange",()=>{if(!document.hidden&&active&&!closing){getCaps(true);refreshHistory(true)}});
// Explicit local launcher deep link; register the local console tab before fetching history.
if(location.hash==="#studio"){pulse().then(()=>{if(!closing)showTab(true)})}
window.addEventListener("pagehide",()=>{if(refreshTimer)clearInterval(refreshTimer);releaseAudio()});
window.addEventListener("pageshow",e=>{if(e.persisted){refreshTimer=setInterval(refreshTick,2000);if(active){getCaps(true);refreshHistory(true)}}});
})();
"""
