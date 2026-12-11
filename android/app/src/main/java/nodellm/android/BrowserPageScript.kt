package nodellm.android

/** Scripts the :browser process runs inside a page. No `$` and no external input in them: arguments are passed as JSON literals by [call]. */
object BrowserPageScript {
    /** Injected first into every HTML document (see HtmlPreamble): WebSocket, WebRTC and workers (which open sockets of their own) cannot be policed by the request interceptor, so pages lose them (best effort, see docs). */
    const val HARDEN = "(function(){var no=function(){throw new Error('Not available in the node browser')};" +
        "['WebSocket','Worker','SharedWorker','WebTransport','RTCPeerConnection','webkitRTCPeerConnection','EventSource'].forEach(function(n){try{Object.defineProperty(window,n,{value:no,configurable:false})}catch(e){}});" +
        "try{Object.defineProperty(navigator,'serviceWorker',{value:undefined,configurable:false})}catch(e){}})()"

    /** Walks the visible DOM once, numbering links, buttons, inputs, selects and checkboxes; returns JSON text of {url,title,e:[[kind,id,text]]}. */
    const val SNAPSHOT = """(function(){
var els=[],out=[],buf='';
var SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEMPLATE:1,SVG:1,CANVAS:1,IFRAME:1,HEAD:1,OBJECT:1,EMBED:1};
var BLOCK={DIV:1,P:1,LI:1,UL:1,OL:1,H1:1,H2:1,H3:1,H4:1,H5:1,H6:1,TR:1,BR:1,SECTION:1,ARTICLE:1,HEADER:1,FOOTER:1,NAV:1,MAIN:1,TABLE:1,FORM:1,PRE:1,BLOCKQUOTE:1};
function flush(){var t=buf.replace(/\s+/g,' ').trim();if(t)out.push(['t',0,t]);buf='';}
function shown(e){var s=getComputedStyle(e);return s.display!=='none'&&s.visibility!=='hidden';}
function label(e){return (e.getAttribute('aria-label')||e.innerText||e.value||e.placeholder||e.title||e.alt||e.name||'').toString().replace(/\s+/g,' ').trim().slice(0,200);}
function kindOf(e,tag){var t=(e.type||'').toLowerCase();
if(tag==='a')return e.getAttribute('href')?'link':null;
if(tag==='button'||e.getAttribute('role')==='button'||(tag==='input'&&/^(submit|button|reset)$/.test(t)))return 'button';
if(tag==='select')return 'select';
if(tag==='input'&&/^(checkbox|radio)$/.test(t))return 'checkbox';
if(tag==='textarea'||(tag==='input'&&!/^(hidden|file|password)$/.test(t)))return 'input';
return null;}
function walk(n){
if(out.length>5000||els.length>800)return;
if(n.nodeType===3){buf+=' '+n.nodeValue;return;}
if(n.nodeType!==1)return;
var tag=n.tagName.toUpperCase();if(SKIP[tag]||!shown(n))return;
var kind=kindOf(n,tag.toLowerCase());
if(kind){flush();els.push(n);out.push([kind,els.length,label(n)]);return;}
var block=BLOCK[tag];if(block)flush();
for(var c=n.firstChild;c;c=c.nextSibling)walk(c);
if(block)flush();}
walk(document.body||document.documentElement);flush();
Object.defineProperty(window,'__nodeBrowser',{value:{els:els},configurable:true,enumerable:false});
return JSON.stringify({url:location.href,title:document.title||'',e:out});})()"""

    /** Looks an element up by the number of the last snapshot; scripts built on it answer 'missing' when it is gone. */
    private fun withElement(id: Int, body: String) = "(function(){var s=window.__nodeBrowser;var e=s&&s.els[$id-1];if(!e||!e.isConnected)return 'missing';$body})()"

    fun click(id: Int) = withElement(id, "e.scrollIntoView({block:'center'});e.click();return 'ok';")

    fun type(id: Int, text: String, submit: Boolean): String = withElement(id,
        "var tag=e.tagName.toLowerCase();var t=(e.type||'').toLowerCase();var v=${quote(text)};" +
        "if(tag==='select'){var o=[].slice.call(e.options).filter(function(x){return x.text.trim().toLowerCase()===v.toLowerCase()||x.value===v})[0];if(!o)return 'nooption';e.value=o.value;e.dispatchEvent(new Event('change',{bubbles:true}));return 'ok';}" +
        "if(tag!=='input'&&tag!=='textarea'||/^(checkbox|radio|submit|button|reset)$/.test(t))return 'notinput';e.focus();" +
        "var d=Object.getOwnPropertyDescriptor(tag==='textarea'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype,'value');d.set.call(e,v);" +
        "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));" +
        (if (submit) "var f=e.form;if(f&&f.requestSubmit){f.requestSubmit();}else if(f){f.submit();}else{['keydown','keypress','keyup'].forEach(function(k){e.dispatchEvent(new KeyboardEvent(k,{key:'Enter',keyCode:13,bubbles:true}))});}" else "") +
        "return 'ok';")

    /** A JSON string literal is a valid JavaScript string literal except for two separator characters. */
    private fun quote(text: String) = org.json.JSONObject.quote(text).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
}
