"""Additional fixture-only integration checks in the authenticated page realm."""
import json
import os
from bidi import BrowserProtocol
from browser_licenses import check as check_licenses


def check(url,root,actions=False,timeline=False,tools=False):
    reports={'licenseAssets':check_licenses(url,root)}
    prompts=os.environ.get("NODELLM_PROMPTS")=="1"
    history=os.environ.get("NODELLM_HISTORY_SEARCH")=="1"
    math=os.environ.get("NODELLM_MATH")=="1"
    title=os.environ.get("NODELLM_HISTORY_TITLE")=="1"
    activity=os.environ.get("NODELLM_ACTIVITY")=="1"
    hold=os.environ.get("NODELLM_MESSAGE_HOLD")=="1"
    continuation=os.environ.get("NODELLM_CONTINUE")=="1"
    if not actions and not timeline and not tools and not prompts and not history and not math and not hold and not title and not activity and not continuation:return reports
    protocol=BrowserProtocol(url)
    try:
        for enabled,name,file in [(continuation,'continuation','continue-ui'),(activity,'activity','activity-ui'),(actions,'chatActions','chat-actions-ui'),(timeline,'timeline','timeline-ui'),(tools,'toolCards','tool-cards-ui'),(prompts,'prompts','prompt-ui'),(history,'historySearch','history-search-ui'),(math,'math','math-ui'),(hold,'messageHold','message-hold-ui'),(title,'historyTitle','history-title-ui')]:
            if not enabled:continue
            function='__continueSmoke' if name=='continuation' else '__activitySmoke' if name=='activity' else '__historyTitleSmoke' if name=='historyTitle' else '__messageHoldSmoke' if name=='messageHold' else '__mathSmoke' if name=='math' else '__historySearchSmoke' if name=='historySearch' else '__promptSmoke' if name=='prompts' else '__chatActionsSmoke' if name=='chatActions' else '__toolCardsSmoke' if name=='toolCards' else '__timelineSmoke'
            if name in ('timeline','messageHold'):
                protocol.evaluate((root/'tools/eval/timeline-anchor-ui.js').read_text())
                reports['anchorCases']=json.loads(protocol.evaluate('(async()=>JSON.stringify(await window.__timelineAnchorSmoke()))()'));assert reports['anchorCases']['passed'],reports['anchorCases']
            if name=='toolCards':protocol.evaluate((root/'tools/eval/tool-fixture.js').read_text())
            protocol.evaluate((root/f'tools/eval/{file}.js').read_text())
            reports[name]=json.loads(protocol.evaluate(f'(async()=>JSON.stringify(await window.{function}()))()'))
            assert reports[name]['passed'],reports[name]
            if name=='continuation' and os.environ.get('NODELLM_KV_BUDGET')=='1':
                from native_budget import check as check_budget
                reports['nativeBudget']=check_budget(root)
        if activity:
            import base64
            protocol.evaluate("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=general]').click();document.querySelector('#profile-activity').click()")
            import time
            deadline=time.monotonic()+15
            while protocol.evaluate("document.querySelector('#activity-body').hidden"):
                assert time.monotonic()<deadline,'Activity screenshot timed out';time.sleep(.1)
            for name,width in [('desktop',1200),('mobile',390)]:
                protocol.call('browsingContext.setViewport',{'context':protocol.context,'viewport':{'width':width,'height':844}})
                time.sleep(.1)
                assert protocol.evaluate("document.querySelector('#activity-dialog').scrollWidth<=document.querySelector('#activity-dialog').clientWidth")
                assert protocol.evaluate("(()=>{const s=document.querySelector('.activity-scroll');return s.scrollLeft+s.clientWidth>=s.scrollWidth-2;})()"),'Latest activity must be visible on mobile'
                for theme in ('light','dark'):
                    protocol.evaluate(f"document.documentElement.dataset.theme='{theme}'")
                    shot=protocol.call('browsingContext.captureScreenshot',{'context':protocol.context})['data']
                    (root/os.environ['NODELLM_LAN_STATE']/'browser'/f'activity-{name}-{theme}.png').write_bytes(base64.b64decode(shot))
            protocol.evaluate("document.querySelector('#activity-close').click();delete document.documentElement.dataset.theme")
            protocol.call('browsingContext.setViewport',{'context':protocol.context,'viewport':None})
    finally:protocol.close()
    return reports
