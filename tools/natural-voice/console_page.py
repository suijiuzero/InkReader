"""Dependency-free local desktop voice console. No source data or credentials in status."""
from html import escape
from text_studio_page import STUDIO_CSS, STUDIO_TABS, STUDIO_HTML, STUDIO_WAVEFORM_JS, STUDIO_JS

def render_console(csrf,configured,region,style,styles):
    options="".join(f'<option value="{escape(s,quote=True)}"{" selected" if s==style else ""}>{escape(s or "默认标准")}</option>' for s in styles)
    return (PAGE.replace("@CSRF@",escape(csrf,quote=True)).replace("@REGION@",escape(region,quote=True))
            .replace("@OPTIONS@",options).replace("@CONFIGURED@","已配置" if configured else "未配置")
            .replace("@STUDIO_CSS@",STUDIO_CSS).replace("@STUDIO_TABS@",STUDIO_TABS)
            .replace("@STUDIO_HTML@",STUDIO_HTML).replace("@STUDIO_JS@",STUDIO_WAVEFORM_JS+STUDIO_JS))

PAGE=r"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><meta name="color-scheme" content="light"><title>墨阅 · 电脑语音控制台</title>
<style>
:root{font-synthesis:none;color:#242724;background:#f3f3ef;--paper:#fff;--line:#e6e7e2;--muted:#767d76;--ink:#252c26;--accent:#526653;--soft:#edf1ec;--warn:#a06e31;--bad:#a64d48;--radius:22px}
*{box-sizing:border-box}body{margin:0;font:15px/1.55 "Segoe UI","Microsoft YaHei",system-ui,sans-serif;letter-spacing:.015em}button,input,select{font:inherit}button{cursor:pointer}button:focus-visible,a:focus-visible,input:focus-visible,summary:focus-visible,select:focus-visible{outline:2px solid #526653;outline-offset:3px}.shell{max-width:1240px;margin:auto;padding:28px 34px 50px}
.top{display:flex;align-items:center;justify-content:space-between;padding:12px 0 25px;border-bottom:1px solid #dfe3db}.brand{display:flex;align-items:center;gap:13px}.mark{background:#27322a;color:#fff;width:44px;height:44px;border-radius:13px;display:grid;place-items:center;font-size:24px;font-family:"STSong",serif}.brand-name{font-size:19px;font-weight:650}.eyebrow{font-size:11px;color:var(--muted);letter-spacing:.13em;text-transform:uppercase}.connection{display:flex;align-items:center;gap:8px;border:1px solid #dbe2d7;background:var(--soft);border-radius:100px;padding:8px 13px;font-size:12px;font-weight:600;color:#526653}.dot{width:8px;height:8px;border-radius:50%;background:#758c72}.connection[data-offline="true"] .dot{background:#ba6257}.hero{display:flex;justify-content:space-between;align-items:end;padding:35px 0 20px;gap:20px}.hero h1{font-size:clamp(30px,4vw,42px);font-weight:600;letter-spacing:-.045em;margin:4px 0 7px}.hero p{color:var(--muted);margin:0}.uptime{text-align:right;font-size:12px;color:var(--muted);white-space:nowrap}.uptime strong{display:block;font-size:23px;color:#333b33;font-weight:600;font-variant-numeric:tabular-nums}
.stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px;margin:4px 0 28px}.stat{background:var(--paper);border:1px solid var(--line);border-radius:17px;padding:19px 20px;min-width:0}.stat .label{color:var(--muted);font-size:13px}.stat strong{display:block;font-size:33px;line-height:1.3;letter-spacing:-.035em;margin-top:7px;font-variant-numeric:tabular-nums}.stat small{display:block;color:#838982;margin-top:6px}.heading{display:flex;align-items:center;justify-content:space-between;margin-bottom:13px;gap:16px}.heading h2{font-size:21px;letter-spacing:-.025em;margin:0;font-weight:600}.heading span{font-size:12px;color:var(--muted)}
.engines{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:13px}.engine{background:var(--paper);border:1px solid var(--line);border-radius:var(--radius);padding:21px 21px 15px;min-width:0}.engine-top{display:flex;gap:10px;align-items:center;justify-content:space-between}.engine-title{display:flex;align-items:center;gap:11px;min-width:0}.engine-icon{width:39px;height:39px;border-radius:12px;background:#edf1eb;display:grid;place-items:center;flex-shrink:0}.engine-icon svg{width:21px;height:21px;stroke:#667867;fill:none;stroke-width:1.65;stroke-linecap:round}.engine h3{font-size:16px;margin:0;line-height:1.25;white-space:nowrap;letter-spacing:-.015em}.engine p{margin:4px 0 0;color:#8b908a;font-size:11px;white-space:normal}.pill{border-radius:100px;background:#f1f2ef;color:#737b70;font-size:11px;font-weight:600;padding:5px 9px;white-space:nowrap}.pill[data-state=idle],.pill[data-state=ready]{color:#4f7553;background:#e8f1e6}.pill[data-state=running]{color:#355e83;background:#e7eef6}.pill[data-state=queued],.pill[data-state=preparing],.pill[data-state=deferred]{color:#996e30;background:#f6eee0}.pill[data-state=failed],.pill[data-state=unavailable]{color:#a64d48;background:#f6e9e7}
.engine-numbers{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px 12px;padding:18px 0 11px}.engine-numbers div{border-radius:11px;background:#f6f7f4;padding:10px 11px}.engine-numbers label{display:block;font-size:11px;color:#899087}.engine-numbers strong{display:block;font-size:20px;letter-spacing:-.02em;font-variant-numeric:tabular-nums;line-height:1.5}.engine-bottom{font-size:12px;color:#858a81;border-top:1px solid #eef0ea;padding-top:12px;display:flex;justify-content:space-between;gap:6px}.engine-bottom b{color:#576456;font-weight:600;font-variant-numeric:tabular-nums}
.lower{display:grid;grid-template-columns:1.1fr .9fr;gap:14px;margin-top:19px}.card{background:var(--paper);border:1px solid var(--line);border-radius:var(--radius);padding:24px;min-width:0}.card h2{font-size:19px;font-weight:600;margin:0 0 3px;letter-spacing:-.025em}.card p{margin:0;color:#81877f;font-size:13px}.pairing{margin:19px 0 13px;border:1px dashed #dce1d8;background:#f8f9f6;border-radius:14px;padding:16px 13px;text-align:center}.code{font:600 clamp(17px,3.3vw,23px)/1.3 ui-monospace,Consolas,monospace;letter-spacing:.08em;white-space:pre-wrap;overflow-wrap:anywhere;margin-bottom:12px;min-height:30px;user-select:all}.actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap;justify-content:center}.btn{display:inline-flex;justify-content:center;min-height:39px;align-items:center;border:1px solid #dce2d9;border-radius:10px;background:white;color:var(--ink);font-size:13px;font-weight:500;padding:8px 13px}.btn.primary{background:#314036;border-color:#314036;color:#fff}.btn:hover{background:#edf0ea}.btn.primary:hover{background:#485c4d}.micro{font-size:12px!important;color:#8a9187!important}.rows{margin:16px 0 7px}.row{display:flex;align-items:center;justify-content:space-between;border-top:1px solid #edf0e9;padding:10px 0;gap:9px;color:#727b71;font-size:13px}.row b{font-weight:600;color:#333d33;font-variant-numeric:tabular-nums;text-align:right}.meter{height:7px;background:#edf0ea;border-radius:20px;overflow:hidden;margin:7px 0 10px}.meter div{height:100%;background:#7b957b;width:0%;transition:width .3s}.divider{height:1px;background:#e9ebe5;margin:18px 0}
details.settings{margin-top:14px;padding:0}summary{cursor:pointer;display:flex;align-items:center;justify-content:space-between;gap:10px;padding:19px 23px;font-weight:600;list-style:none}summary::-webkit-details-marker{display:none}summary::after{content:"+";font-size:21px;font-weight:400;color:#848d83}details[open] summary::after{content:"−"}.settings-inner{padding:0 23px 22px}.settings-inner p{margin-top:0}.input-grid{display:grid;grid-template-columns:1.6fr .8fr .8fr;gap:11px;margin-top:15px}.input-grid label{display:block;font-size:12px;color:#747d71;margin-bottom:5px}.input-grid input,.input-grid select{height:42px;width:100%;min-width:0;border:1px solid #dde2d9;border-radius:9px;padding:8px 10px;color:#283329;background:white}.form-actions{display:flex;gap:9px;margin-top:13px}.danger{color:#a64d48}.foot{display:flex;justify-content:space-between;gap:15px;align-items:center;margin-top:24px;color:#858e83;font-size:11px}.status-alert{font-size:12px;color:#a64d48;margin-top:4px;min-height:18px}.lifecycle{display:flex;justify-content:space-between;align-items:center;gap:12px;margin-top:14px;padding-top:13px;border-top:1px solid #edf0e9}.lifecycle span{font-size:12px;color:#667564}.lifecycle .btn{flex-shrink:0}
@media(max-width:900px){.shell{padding:20px 22px 35px}.engines{grid-template-columns:repeat(2,minmax(0,1fr))}.engines .engine:first-child{grid-column:1/-1}.stats{grid-template-columns:repeat(2,minmax(0,1fr))}.lower{grid-template-columns:1fr}.input-grid{grid-template-columns:1fr 1fr}.input-grid>div:first-child{grid-column:1/-1}}
@media(max-width:560px){.shell{padding:12px 14px 28px}.top{padding:10px 0 16px}.mark{width:37px;height:37px;font-size:20px}.brand-name{font-size:15px}.eyebrow{font-size:10px}.connection{padding:7px 9px;font-size:11px}.hero{align-items:start;flex-direction:column;padding:23px 0 15px;gap:8px}.uptime{text-align:left;display:flex;gap:8px;align-items:center}.uptime strong{font-size:14px}.stats{gap:8px;margin-bottom:22px}.stat{padding:12px 14px}.stat strong{font-size:26px}.stat small{font-size:11px}.heading span{font-size:11px;text-align:right}.engines{grid-template-columns:1fr;gap:9px}.engine{padding:17px}.engine-numbers{padding:14px 0 10px}.card{padding:18px}.lower{gap:10px;margin-top:12px}.input-grid{grid-template-columns:1fr}.input-grid>div:first-child{grid-column:auto}.foot{flex-direction:column;align-items:start;gap:5px}}
@STUDIO_CSS@
</style></head>
<body><main class="shell">
<header class="top"><div class="brand"><div class="mark" aria-hidden="true">墨</div><div><div class="brand-name">墨阅</div><div class="eyebrow">DESKTOP VOICE</div></div></div><div class="connection" id="connection"><i class="dot"></i><span id="connected">连接中</span></div></header>
@STUDIO_TABS@
<section id="overview" role="tabpanel" aria-labelledby="tabOverview">
<div class="hero"><div><div class="eyebrow">电脑语音 · 运行概览</div><h1>让声音，自然流动。</h1><p>本地朗读、智能声线与预热队列，一个地方掌握。</p></div><div class="uptime">本次运行 <strong id="uptime">—</strong></div></div>
<div class="stats">
<div class="stat"><span class="label">神经语音预热</span><strong id="pending">—</strong><small>队列 / 最多 <span id="queueLimit">24</span> 段</small></div>
<div class="stat"><span class="label">缓存就绪</span><strong id="cached">—</strong><small>可播放音频段</small></div>
<div class="stat"><span class="label">神经语音成功</span><strong id="neural">—</strong><small>本次运行 · 播放响应</small></div>
<div class="stat"><span class="label">安全单声回退</span><strong id="fallback">—</strong><small>避免等待与突然停读</small></div>
</div>
<div class="heading"><h2>语音引擎</h2><span>本地状态 · 每 2 秒刷新</span></div>
<div class="engines">
<section class="engine" id="system">
<div class="engine-top"><div class="engine-title"><div class="engine-icon"><svg viewBox="0 0 24 24"><path d="M4 10v4 M8 7v10 M12 4v16 M16 7v10 M20 10v4"/></svg></div><div><h3>系统语音</h3><p>Windows SAPI · 快速回退</p></div></div><span class="pill" data-k="status">检测中</span></div>
<div class="engine-numbers"><div><label>等待中</label><strong data-k="queued">—</strong></div><div><label>已合成</label><strong data-k="completed">—</strong></div><div><label>正在处理</label><strong data-k="running">—</strong></div><div><label>失败次数</label><strong data-k="failed">—</strong></div></div><div class="engine-bottom">最近处理 <b data-k="lastMs">—</b></div></section>
<section class="engine" id="qwen">
<div class="engine-top"><div class="engine-title"><div class="engine-icon"><svg viewBox="0 0 24 24"><path d="M4 4h16v16H4z M8 12h8 M12 8v8 M2 9h2 M2 15h2 M20 9h2 M20 15h2 M9 2v2 M15 2v2 M9 20v2 M15 20v2"/></svg></div><div><h3>Qwen TTS</h3><p>本地神经合成 · 人物</p></div></div><span class="pill" data-k="status">检测中</span></div>
<div class="engine-numbers"><div><label>预热队列</label><strong data-k="queued">—</strong></div><div><label>缓存就绪</label><strong data-k="cached">—</strong></div><div><label>等待资源</label><strong data-k="deferred">—</strong></div><div><label>失败次数</label><strong data-k="failed">—</strong></div></div><div class="engine-bottom">最近批次 <b data-k="lastMs">—</b></div><div class="micro" data-k="lastReason"></div></section>
<section class="engine" id="cosy">
<div class="engine-top"><div class="engine-title"><div class="engine-icon"><svg viewBox="0 0 24 24"><path d="M3 12c2 0 2-5 4-5s2 10 5 10 2-10 5-10 2 5 4 5"/></svg></div><div><h3>CosyVoice</h3><p>本地神经合成 · 旁白 / 人物</p></div></div><span class="pill" data-k="status">检测中</span></div>
<div class="engine-numbers"><div><label>预热队列</label><strong data-k="queued">—</strong></div><div><label>缓存就绪</label><strong data-k="cached">—</strong></div><div><label>等待资源</label><strong data-k="deferred">—</strong></div><div><label>失败次数</label><strong data-k="failed">—</strong></div></div><div class="engine-bottom">最近批次 <b data-k="lastMs">—</b></div><div class="micro" data-k="lastReason"></div></section>
</div>
<div class="lower">
<section class="card"><h2>设备连接</h2><p>同一可信 Wi-Fi 下打开手机墨阅，在听书面板连接电脑。</p><div class="pairing"><div class="code" id="pair" aria-live="polite">•••• •••• •••• ••••</div><div class="actions"><button class="btn primary" id="reveal">显示配对码</button><button class="btn" id="copy">复制配对码</button></div><div class="status-alert" id="pairMessage" aria-live="polite"></div></div><p class="micro">已经配对无需重新配对；代码仅在主动查看时显示。电脑离线时自动采用手机语音。</p><div class="lifecycle"><span id="consoleNote">正在接管浏览器生命周期…</span><button class="btn danger" id="exitService" type="button">退出语音服务</button></div><p class="micro" style="margin-top:8px">关闭最后一个控制台页面后，服务在短暂宽限后退出；后台启动但未打开控制台时保持常驻。</p></section>
<section class="card"><h2>播放与缓存</h2><p>仅统计本次服务启动后的真实请求。</p><div class="rows"><div class="row"><span>鲸鲸基础朗读</span><b id="breezeState">—</b></div><div class="row"><span>鲸鲸新合成 / 缓存命中</span><b id="breezeCache">—</b></div><div class="row"><span>上次成功请求 · 语速 / 音调</span><b id="voiceParams">—</b></div><div class="row"><span>最近播放方式</span><b id="lastMode">暂无</b></div><div class="row"><span>上次成功的电脑音源</span><b id="lastSource">暂无</b></div><div class="row"><span>最近失败原因</span><b id="lastFailure">暂无</b></div><div class="row"><span>正在响应的播放请求</span><b id="active">—</b></div><div class="row"><span>电脑单声响应（含回退） / 请求失败</span><b id="systemRequests">—</b></div><div class="row"><span>最近一次响应耗时</span><b id="lastMs">—</b></div></div><div class="row"><span>内存音频缓存</span><b id="cacheSize">—</b></div><div class="meter" role="progressbar" aria-label="音频缓存内存用量"><div id="meter"></div></div><p class="micro">百分比仅为已准备缓存占用，不是合成进度。等待资源的片段尚未合成，可继续单声听书。</p></section>
</div>
<details class="card settings"><summary>Azure 云端晓晓配置 <span class="pill" id="cloud">@CONFIGURED@</span></summary><div class="settings-inner"><p>可选设置。不会回显已有密钥，留空保存可保留原密钥。</p><form method="post" action="/local/azure"><input type="hidden" name="csrf" value="@CSRF@"><div class="input-grid"><div><label for="ak">Azure Speech Key</label><input id="ak" type="password" name="azure_key" autocomplete="off" placeholder="输入或更新密钥"></div><div><label for="ar">区域 Region</label><input id="ar" name="azure_region" value="@REGION@" placeholder="eastasia"></div><div><label for="as">朗读风格</label><select id="as" name="azure_style">@OPTIONS@</select></div></div><div class="form-actions"><button class="btn primary" name="action" value="save">保存配置</button><button class="btn danger" name="action" value="clear">清除云端配置</button></div></form></div></details>
</section>
@STUDIO_HTML@
<footer class="foot"><span>墨阅 · 电脑语音控制台</span><span>本地运行 · 状态与工作台文字仅本机可见</span></footer>
</main><script>
"use strict";
const el=id=>document.getElementById(id),csrf=document.querySelector('input[name=csrf]').value;
const names={initializing:"检测中",idle:"可用 · 空闲",ready:"可用",queued:"排队中",preparing:"检查缓存",running:"正在合成",deferred:"等待资源",unavailable:"不可用",failed:"失败",unknown:"待确认"};
const reasonNames={ram_low_start:"等待资源：可用内存需连续两次达到 6400 MiB",ram_low_runtime:"等待资源：运行内存低于 2200 MiB，已保护退出",gpu_busy:"等待资源：GPU 正忙或暂不可用",lease_busy:"等待资源：本地模型独占锁忙",service_closing:"服务正在退出",synthesis_failed:"最近一批未能完成真实合成"};
const modeNames={system:"电脑基础单声",neural:"电脑多人声",fallback:"电脑基础单声回退",failed:"请求失败"};
const sourceNames={pc_xiaoxiao:"本地晓晓",pc_xiaoxiao_cloud:"云端晓晓",pc_breeze:"本地鲸鲸",pc_basic:"电脑基础模型",pc_nanami:"本地七海",pc_system_ja:"电脑日语系统声音",pc_system:"电脑系统声音",pc_system_male:"电脑系统男声",pc_system_female:"电脑系统女声",pc_system_multivoice:"电脑系统多声",pc_neural:"电脑神经多人声"};
const failures={request_invalid:"电脑未接受此朗读片段",sapi_busy:"电脑语音繁忙",sapi_select_failed:"电脑音色选择失败",sapi_speak_failed:"电脑 SAPI 朗读失败",sapi_output_failed:"电脑音频输出失败",sapi_read_failed:"电脑音频读取失败",sapi_worker_timeout:"电脑语音超时",sapi_worker_protocol:"电脑语音助手异常",sapi_unavailable:"电脑语音暂不可用",cloud_unavailable:"电脑云端语音不可用",breeze_busy:"鲸鲸 GPU/内存资源繁忙",breeze_unavailable:"鲸鲸本地模型不可用",breeze_timeout:"鲸鲸合成或加载超时",basic_busy:"基础模型等待资源",basic_unavailable:"所选电脑基础模型不可用",basic_timeout:"基础模型合成超时",invalid_audio:"电脑返回音频无效",bridge_unavailable:"电脑语音请求失败"};
const number=v=>Number.isFinite(v)?v.toLocaleString("zh-CN"): "—";
const duration=v=>Number.isFinite(v)?(v<1000?v+" ms":(v/1000).toFixed(1)+" 秒"):"—";
function set(id,v){el(id).textContent=v}
function engine(id,o){o=o||{};const root=el(id);root.querySelectorAll("[data-k]").forEach(e=>{const k=e.dataset.k,v=o[k];if(k==="status"){e.textContent=names[v]||"待确认";e.dataset.state=v||"unknown"}else if(k==="lastMs"){e.textContent=duration(v)}else if(k==="lastReason"){e.textContent=reasonNames[v]||""}else if(k==="running"){e.textContent=v===true?"1":v===false?"0":"—"}else{e.textContent=number(v)}})}
let pendingPoll=false;
async function refresh(){if(pendingPoll)return;pendingPoll=true;try{
 const r=await fetch("/local/status",{cache:"no-store",headers:{"X-InkReader-Console":csrf}});if(!r.ok)throw Error();const x=await r.json(),p=x.playback||{},c=x.cache||{},eng=x.engines||{},q=eng.qwen||{},v=eng.cosy||{};
 el("connection").dataset.offline="false";set("connected","服务在线");
 const sec=x.uptimeSeconds||0;set("uptime",Math.floor(sec/3600)+"h "+Math.floor(sec/60)%60+"m");
 set("pending",number((q.queued||0)+(v.queued||0)));set("queueLimit",number(x.queueLimit));set("cached",number(c.entries));set("neural",number(p.neural));set("fallback",number(p.fallback));
 engine("system",x.system);engine("qwen",q);engine("cosy",v);
 const b=x.breeze||{};set("breezeState",!b.available?"未配置":!b.resident?"可用 · 按需加载":b.profile==="low"?"常驻 · 低显存":"常驻 · GPU");
 set("breezeCache",b.generated==null?"—":number(b.generated)+" / "+number(b.cacheHits));set("voiceParams",p.lastRate==null||p.lastPitch==null?"—":Number(p.lastRate).toFixed(2)+"× / "+Number(p.lastPitch).toFixed(2)+"×");
 set("lastMode",modeNames[p.lastMode]||"暂无");set("lastSource",(p.lastSource==="pc_basic"&&(x.basicVoiceModels||[]).find(v=>v.id===p.lastBasicModel)?.title)||sourceNames[p.lastSource]||"暂无");set("lastFailure",failures[p.lastFailure]||(p.lastMode==="failed"?"电脑语音请求失败（未提供详情）":"暂无"));set("active",number(p.active));set("systemRequests",number((p.system||0)+(p.fallback||0))+" / "+number(p.failed));set("lastMs",duration(p.lastMs));
 const mb=b=>(b/1048576).toFixed(1)+" MB";set("cacheSize",Number.isFinite(c.bytes)?mb(c.bytes)+" / "+mb(c.limitBytes):"—");el("meter").style.width=(Number.isFinite(c.bytes)&&c.limitBytes?Math.min(100,100*c.bytes/c.limitBytes):0)+"%";
 set("cloud",x.cloudConfigured?"已配置":"未配置");
 const lifecycle=x.console||{};set("consoleNote",lifecycle.closing?"正在退出服务…":lifecycle.managed?"浏览器托管 · "+(lifecycle.tabs||0)+" 个控制台":"后台常驻 · 尚未打开控制台");
 }catch(e){el("connection").dataset.offline="true";set("connected","连接中断")}finally{pendingPoll=false}}
const mask="•••• •••• •••• ••••";let revealed=false,timer;
function hide(){revealed=false;set("pair",mask);set("reveal","显示配对码");clearTimeout(timer)}
async function code(){const r=await fetch("/local/pair-code",{method:"POST",headers:{"X-InkReader-Console":csrf},cache:"no-store"});if(!r.ok)throw Error();const x=await r.json();if(typeof x.code!=="string"||!x.code)throw Error();return x.code}
el("reveal").addEventListener("click",async()=>{if(revealed){hide();return}try{const k=await code();set("pair",k);revealed=true;set("reveal","隐藏配对码");set("pairMessage","30 秒后自动隐藏");timer=setTimeout(()=>{hide();set("pairMessage","")},30000)}catch(e){set("pairMessage","无法获取配对码，请刷新页面")}})
el("copy").addEventListener("click",async()=>{try{const k=await code();if(!navigator.clipboard)throw Error();await navigator.clipboard.writeText(k);set("pairMessage","配对码已复制")}catch(e){set("pairMessage","复制不可用，请点击显示后手动复制")}})
document.addEventListener("visibilitychange",()=>{if(document.hidden){hide();set("pairMessage","")}});
let tabId,closing=false,watchAbort=null,pulseTimer=null,retryTimer=null;
function randomSession(){return Array.from(crypto.getRandomValues(new Uint8Array(16)),v=>v.toString(16).padStart(2,"0")).join("")}
function consolePost(action,extra={},signal){return fetch("/local/console/"+action,{method:"POST",headers:{"Content-Type":"application/json","X-InkReader-Console":csrf},body:JSON.stringify({session:tabId,...extra}),cache:"no-store",signal})}
async function pulse(){if(closing)return;try{await consolePost("pulse")}catch(e){}}
async function watch(){
 if(closing)return;const id=tabId;watchAbort=new AbortController();
 try{
   const response=await consolePost("watch",{},watchAbort.signal);
   if(!response.ok||!response.body)throw Error();
   const reader=response.body.getReader();while(!closing&&id===tabId){const chunk=await reader.read();if(chunk.done)break}
 }catch(e){}
 if(!closing&&id===tabId){retryTimer=setTimeout(watch,2000)}
}
function stopTab(){if(closing)return;closing=true;clearInterval(pulseTimer);clearTimeout(retryTimer);if(watchAbort)watchAbort.abort()}
function depart(){
 if(closing)return;const body=JSON.stringify({session:tabId,csrf});stopTab();
 try{if(!navigator.sendBeacon("/local/console/leave",new Blob([body],{type:"application/json"}))){
    fetch("/local/console/leave",{method:"POST",headers:{"Content-Type":"application/json","X-InkReader-Console":csrf},body,keepalive:true}).catch(()=>{})
 }}catch(e){fetch("/local/console/leave",{method:"POST",headers:{"Content-Type":"application/json","X-InkReader-Console":csrf},body,keepalive:true}).catch(()=>{})}
}
function startTab(){tabId=randomSession();closing=false;pulse();watch();pulseTimer=setInterval(pulse,10000)}
window.addEventListener("pagehide",depart);
window.addEventListener("pageshow",e=>{if(e.persisted){stopTab();startTab()}});
el("exitService").addEventListener("click",async()=>{if(!confirm("退出电脑语音服务？其他标签页与正在进行的朗读也会断开。"))return;
 try{const r=await consolePost("exit");if(!r.ok)throw Error();stopTab();set("consoleNote","正在退出电脑语音服务…");el("exitService").disabled=true}catch(e){set("consoleNote","退出失败，可稍后重试")}})
startTab();refresh();setInterval(refresh,2000);
@STUDIO_JS@
</script></body></html>"""

# No console credential or local configuration is embedded in this public shell.
BOOTSTRAP = """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<title>墨阅 · 电脑语音</title><body>
<p id="note">请从墨阅电脑语音启动器打开控制台。</p>
<script>
(async () => {
  const args = new URLSearchParams(location.hash.slice(1));
  const launch = args.get("launch");
  if (launch) history.replaceState(null, "", args.has("studio") ? "/#studio" : "/");
  let token = sessionStorage.getItem("ink-console");
  if (launch) {
    const grant = await fetch("/local/console/claim", {
      method:"POST", headers:{"X-InkReader-Launch":launch}, cache:"no-store"
    });
    if (!grant.ok) throw Error();
    token = (await grant.json()).token;
  }
  if (!token) return;
  const page = await fetch("/", {headers:{"X-InkReader-Console":token},cache:"no-store"});
  if (!page.ok || page.headers.get("X-InkReader-Page") !== "1") throw Error();
  const html = await page.text();
  sessionStorage.setItem("ink-console",token);
  document.open();
  document.write(html);
  document.close();
})().catch(() => {
  sessionStorage.removeItem("ink-console");
  document.getElementById("note").textContent="入口已失效，请重新运行墨阅电脑语音启动器。";
});
</script></body></html>"""
