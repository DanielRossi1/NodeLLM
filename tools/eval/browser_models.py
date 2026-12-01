"""Client Models remains read-only while its details expand on narrow screens."""
import base64
import time


def check(request,execute,session,folder):
    assert execute("return document.querySelector('#model-hub').tagName==='SECTION' && document.querySelector('#model-import').closest('[data-native-only]').hidden")
    assert execute("return !document.querySelector('#model-capabilities button') && !document.querySelector('#model-capabilities input')")
    details="document.querySelector('#model-capabilities>.model-disclosure')"
    assert execute(f"return !{details}.open")
    original=execute("return {theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')}")
    captures=[]
    try:
        for width,theme in [(320,'light'),(390,'dark'),(1200,'light')]:
            request('POST',f'/session/{session}/window/rect',{'width':width,'height':900})
            execute("return import('/theme.js').then(t=>t.setTheme(arguments[0]))",theme)
            execute("document.querySelector('#content').scrollTop=0")
            time.sleep(.1)
            assert execute("return document.documentElement.scrollWidth<=innerWidth && document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth")
            execute(f"{details}.querySelector('summary').click()")
            assert execute(f"return {details}.open && !document.querySelector('#model-capabilities form')")
            path=folder/f'models-client-{width}-{theme}.png';path.write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')));captures.append(path.name)
            execute(f"{details}.querySelector('summary').click()")
    finally:
        execute("return import('/theme.js').then(t=>{t.setTheme(arguments[0].theme||'system');const s=arguments[0].stored;if(s===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',s);})",original)
        assert execute("return {theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')}")==original
        request('POST',f'/session/{session}/window/rect',{'width':1200,'height':900})
    return {'passed':True,'readOnly':True,'collapsedInitially':True,'expansion':True,'mobileAndDesktop':True,'captures':captures}
