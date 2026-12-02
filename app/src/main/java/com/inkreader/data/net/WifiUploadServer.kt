package com.inkreader.data.net

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.security.SecureRandom

/**
 * WiFi 传书的局域网小服务。
 *
 * 只监听本机局域网端口，且**路径里必须带一次性口令**（`/t/<token>`）：
 * 同一 WiFi 下不知道口令的设备一律 403，避免在公共网络里变成开放的上传口。
 *
 * 收到的文件先落到 `cacheDir/wifi-inbox/`，再通过 [onFiles] 交给上层，走的仍然是
 * 正常的导入流程（预分章预览、切分档位等都在那一步，不在这里重复实现）。
 */
class WifiUploadServer(
    private val inbox: File,
    private val token: String,
    private val onFiles: (List<File>) -> Unit,
    port: Int = PORT
) : NanoHTTPD(port) {

    init {
        inbox.mkdirs()
    }

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri ?: "/"
        if (!TokenGate.matches(path, token)) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain; charset=utf-8", "forbidden")
        }
        return when (session.method) {
            Method.GET -> when {
                path.endsWith("/favicon.ico") ->
                    newFixedLengthResponse(Response.Status.NO_CONTENT, "text/plain; charset=utf-8", "")
                else -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", uploadPage())
            }
            Method.POST -> handleUpload(session)
            else -> newFixedLengthResponse(
                Response.Status.METHOD_NOT_ALLOWED, "text/plain; charset=utf-8", "method not allowed"
            )
        }
    }

    private fun handleUpload(session: IHTTPSession): Response {
        val declaredSize = session.headers["content-length"]?.toLongOrNull()
        if (declaredSize != null && declaredSize > MAX_BYTES_PER_FILE + 1024 * 1024) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json; charset=utf-8",
                "{\"saved\":0,\"error\":\"file too large\"}")
        }
        val tempFiles = linkedMapOf<String, String>()
        try {
            session.parseBody(tempFiles)
        } catch (e: Exception) {
            // 把原因带回去：网页端能看到失败信息，排查时也不用再猜
            return newFixedLengthResponse(
                Response.Status.BAD_REQUEST, "application/json; charset=utf-8",
                "{\"saved\":0,\"error\":\"invalid upload\"}"
            )
        }
        val saved = ArrayList<File>()
        for ((field, tempPath) in tempFiles) {
            if (saved.size >= MAX_FILES_PER_REQUEST) break
            val temp = File(tempPath)
            if (!temp.isFile) continue
            // 超过单文件上限的直接丢弃（NanoHTTPD 已经把请求体落到临时文件，这里不能放行）
            if (temp.length() > MAX_BYTES_PER_FILE) {
                temp.delete()
                continue
            }
            // NanoHTTPD 2.3.1 不会把 multipart 的文件名放进 parameters，
            // 所以上传页会额外带一个 name 字段（每个请求只传一个文件）。
            val rawName = session.parameters["name"]?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: session.parameters[field]?.firstOrNull()
            val name = FileNames.sanitize(
                FileNames.decodeUploadName(rawName),
                fallback = "upload-${System.currentTimeMillis()}"
            )
            // Publish only complete files. Reopening the drawer while a request is
            // finishing must never expose half a book as ready to import.
            val incoming = File(inbox, ".incoming")
            val stage = runCatching {
                check(incoming.isDirectory || incoming.mkdirs() || incoming.isDirectory)
                File.createTempFile("upload-", ".part", incoming)
            }.getOrNull() ?: continue
            try {
                temp.copyTo(stage, overwrite = true)
                // Concurrent requests must choose a name and publish under one lock.
                synchronized(UPLOAD_LOCK) {
                    val dest = FileNames.uniqueDest(inbox, name)
                    check(stage.renameTo(dest))
                    saved += dest
                }
            } catch (_: Exception) {
                // Leave no partially received book in the pending list.
            } finally {
                stage.delete()
            }
        }
        if (saved.isNotEmpty()) onFiles(saved)
        return newFixedLengthResponse(
            if (saved.isEmpty()) Response.Status.BAD_REQUEST else Response.Status.OK, "application/json; charset=utf-8",
            "{\"saved\":${saved.size}}"
        )
    }

    private fun uploadPage(): String = PAGE_TEMPLATE.replace("__TOKEN__", token)

    companion object {
        /** 端口固定，方便用户记住；和漫画阅读器的 8910 错开以免同一台手机两个 App 抢端口。 */
        const val PORT = 8790
        const val INBOX_DIR = "wifi-inbox"

        /** 单次请求最多收多少个文件，避免一次灌爆缓存。 */
        const val MAX_FILES_PER_REQUEST = 24

        /** 单文件上限 1 GiB：漫画/PDF 够用，同时防止把手机存储写满。 */
        const val MAX_BYTES_PER_FILE = 1L * 1024 * 1024 * 1024

        private const val TOKEN_HEX_LENGTH = 32
        private val UPLOAD_LOCK = Any()

        fun newToken(): String {
            val bytes = ByteArray(TOKEN_HEX_LENGTH / 2)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        fun urlFor(ip: String, token: String): String = "http://$ip:$PORT/t/$token"

        /**
         * 上传页：深色/浅色跟随系统，拖拽 + 多选，逐文件进度。
         * 页面里不出现 `$` 字符，避免和 Kotlin 字符串模板冲突。
         */
        private val PAGE_TEMPLATE = """
<!DOCTYPE html>
<html lang="zh">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>墨阅 · WiFi 传书</title>
<style>
:root{--bg:#f4f5f7;--card:#ffffff;--fg:#15171c;--sub:#5c6373;--faint:#9aa1ae;--line:#e7e9ee;--accent:#3e63dd;--ok:#2e7d32;--bad:#c62828}
@media (prefers-color-scheme:dark){:root{--bg:#111318;--card:#191c22;--fg:#eceef3;--sub:#9aa1ae;--faint:#6b7280;--line:#282c35;--accent:#7f9bff;--ok:#6abf69;--bad:#ef7a7a}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);padding:28px 16px 56px;
font:16px/1.55 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"Helvetica Neue",
Arial,"PingFang SC","Hiragino Sans GB","Microsoft YaHei",sans-serif}
.wrap{max-width:640px;margin:0 auto}
h1{font-size:21px;letter-spacing:.2px;margin:0 0 8px}
.sub{color:var(--sub);font-size:14px;margin:0 0 20px}
.card{background:var(--card);border:1px solid var(--line);border-radius:20px;padding:20px;
box-shadow:0 10px 30px rgba(15,17,22,.06)}
.drop{border:2px dashed var(--line);border-radius:16px;padding:34px 18px;text-align:center;
cursor:pointer;transition:border-color .18s,background .18s}
.drop.on{border-color:var(--accent);background:rgba(62,99,221,.07)}
.drop .big{font-size:15px;font-weight:600;margin-bottom:6px}
.drop .hint{color:var(--sub);font-size:13px}
.pick{margin-top:16px;background:var(--accent);color:#fff;border:0;border-radius:12px;
padding:12px 24px;font-size:15px;font-weight:600;cursor:pointer}
.pick:active{transform:scale(.98)}
ul{list-style:none;padding:0;margin:18px 0 0}
li{border-top:1px solid var(--line);padding:13px 0}
li:first-child{border-top:0}
.row{display:flex;align-items:baseline;gap:10px}
.name{flex:1;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.meta{color:var(--faint);font-size:12px;white-space:nowrap}
.bar{height:4px;border-radius:2px;background:var(--line);margin-top:8px;overflow:hidden}
.bar i{display:block;height:100%;width:0;background:var(--accent);transition:width .12s linear}
.bar.done i{background:var(--ok)}
.ok{color:var(--ok)}
.bad{color:var(--bad)}
.foot{color:var(--sub);font-size:12px;margin-top:18px;line-height:1.6}
</style>
</head>
<body>
<div class="wrap">
  <h1>墨阅 · WiFi 传书</h1>
  <p class="sub">电脑和手机连同一个 WiFi，传好的书会直接进手机书架。</p>
  <div class="card">
    <div class="drop" id="drop">
      <div class="big">把文件拖到这里</div>
      <div class="hint">支持 TXT · EPUB · PDF，可多选</div>
      <button class="pick" id="pick" type="button">选择文件</button>
      <input id="file" type="file" multiple
             accept=".txt,.epub,.pdf,text/plain,application/epub+zip,application/pdf" hidden>
    </div>
    <ul id="list"></ul>
    <div class="foot" id="foot">手机端会弹出导入设置，可以先预览分章再开始导入。</div>
  </div>
</div>
<script>
var TOKEN='__TOKEN__';
var input=document.getElementById('file'),
    drop=document.getElementById('drop'),
    list=document.getElementById('list'),
    foot=document.getElementById('foot');
document.getElementById('pick').addEventListener('click',function(e){e.stopPropagation();input.click();});
drop.addEventListener('click',function(){input.click();});
['dragenter','dragover'].forEach(function(t){
  drop.addEventListener(t,function(e){e.preventDefault();drop.classList.add('on');});
});
['dragleave','drop'].forEach(function(t){
  drop.addEventListener(t,function(e){e.preventDefault();drop.classList.remove('on');});
});
drop.addEventListener('drop',function(e){
  if(e.dataTransfer&&e.dataTransfer.files)uploadAll(e.dataTransfer.files);
});
input.addEventListener('change',function(){if(input.files)uploadAll(input.files);});
function encName(s){
  // 文件名转 URL-safe Base64：避免中文在 multipart 头里被按默认字符集解成问号
  try{
    var bytes=new TextEncoder().encode(s),bin='',i;
    for(i=0;i<bytes.length;i++)bin+=String.fromCharCode(bytes[i]);
    return btoa(bin).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,'');
  }catch(e){return '';}
}
function fmt(n){
  if(n<1024)return n+' B';
  if(n<1048576)return (n/1024).toFixed(0)+' KB';
  if(n<1073741824)return (n/1048576).toFixed(1)+' MB';
  return (n/1073741824).toFixed(2)+' GB';
}
function uploadAll(files){
  var queue=[],i;
  for(i=0;i<files.length;i++)queue.push(files[i]);
  if(!queue.length)return;
  var total=queue.length,ok=0,done=0;
  foot.textContent='正在上传 1 / '+total+' …';
  step();
  function step(){
    if(!queue.length){
      foot.innerHTML='全部完成：成功 <span class="ok">'+ok+'</span> / '+total+' 个。'+
        (ok<total?'<br>失败的文件可以重新选一次。':'');
      return;
    }
    var f=queue.shift();
    var li=document.createElement('li');
    li.innerHTML='<div class="row"><span class="name"></span><span class="meta"></span></div>'+
                 '<div class="bar"><i></i></div>';
    li.querySelector('.name').textContent=f.name;
    li.querySelector('.meta').textContent=fmt(f.size);
    list.appendChild(li);
    var bar=li.querySelector('.bar'),fill=bar.querySelector('i'),meta=li.querySelector('.meta');
    var xhr=new XMLHttpRequest();
    xhr.open('POST','/t/'+TOKEN,true);
    xhr.upload.addEventListener('progress',function(e){
      if(e.lengthComputable)fill.style.width=(e.loaded/e.total*100)+'%';
    });
    xhr.addEventListener('load',function(){
      done++;
      var result=null;
      try{result=JSON.parse(xhr.responseText);}catch(e){}
      if(xhr.status===200&&result&&result.saved>0){
        ok++;fill.style.width='100%';bar.classList.add('done');
        meta.innerHTML='<span class="ok">已收到</span>';
      }else{
        meta.innerHTML='<span class="bad">失败 '+xhr.status+'</span>';
      }
      if(queue.length)foot.textContent='正在上传 '+(done+1)+' / '+total+' …';
      step();
    });
    xhr.addEventListener('error',function(){
      done++;meta.innerHTML='<span class="bad">网络中断</span>';step();
    });
    var fd=new FormData();
    fd.append('name',encName(f.name)||'');
    fd.append('file',f,f.name);
    xhr.send(fd);
  }
}
</script>
</body>
</html>
        """.trimIndent()
    }
}
