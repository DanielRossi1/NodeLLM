"""Owned transcript fixtures and bounded history transport; no model or tool execution."""
import hashlib
import json
import uuid


def fixture(api, marker):
    project=api('POST','/api/projects',{'title':marker+' Work'})
    api('POST',f"/api/projects/{project['id']}/files/write",{'path':'src/main.js','content':'return 55; // 🚀\n','expectedVersion':0})
    chat=api('POST','/api/chats/archive',{'title':marker,'projectId':project['id']})
    rows=[{'type':'user' if i%2==0 else 'assistant','text':f'Row {i} · Violet 🚀 · \\"quoted\\" '+('abc ' * 100),'createdAt':123400+i} for i in range(140)]
    rows[0]['attachmentNotes']=[{'name':'reference.pdf','bytes':42}]
    rows[3]={'type':'tool','text':'Archived display only','complete':False,'toolRunId':str(uuid.uuid4()),'toolDetails':{'name':'code.execute','arguments':{'source':'return 55'},'state':'WAITING_APPROVAL','approval':'PENDING','startedAt':123400}}
    for start in range(0,len(rows),16):chat=api('POST',f"/api/chats/{chat['id']}/messages",{'expectedVersion':chat['version'],'messages':rows[start:start+16]})
    child=api('POST',f"/api/chats/{chat['id']}/fork",{'expectedVersion':chat['version'],'index':138,'mode':'edit','text':'Edited 🚀'})
    api('PATCH',f"/api/chats/{chat['id']}/family",{'archived':True})
    return {'projectIds':[project['id']],'chatIds':[chat['id'],child['id']],'chatId':chat['id'],'rows':140}


def export(api, chat_id=None, version_only=False):
    transfer=api('POST','/api/history/export',{'chatId':chat_id,**({'versionOnly':True} if version_only else {})} if chat_id else {})
    try:
        parts=[];offset=0
        while True:
            chunk=api('GET',f"/api/history/transfers/{transfer['id']}/chunks/{offset}")
            parts.append(chunk['text']);offset=chunk['next']
            if chunk['done']:break
        text=''.join(parts);assert len(text.encode())==transfer['bytes']
        assert hashlib.sha256(text.encode()).hexdigest()==transfer['sha256']
        return text
    finally:api('DELETE',f"/api/history/transfers/{transfer['id']}")


def restore(api, text):
    transfer=api('POST','/api/history/import',{'bytes':len(text.encode()),'sha256':hashlib.sha256(text.encode()).hexdigest()})
    try:
        # Offsets are UTF-16 code units, not Python code points.
        offset=0
        for start in range(0,len(text),2500):
            chunk=text[start:start+2500]
            reply=api('POST',f"/api/history/transfers/{transfer['id']}/chunks",{'offset':offset,'text':chunk})
            offset+=len(chunk.encode('utf-16-le'))//2;assert reply['next']==offset
        result=api('POST',f"/api/history/transfers/{transfer['id']}/commit",{})
        assert api('POST',f"/api/history/transfers/{transfer['id']}/commit",{})==result
        return result
    finally:api('DELETE',f"/api/history/transfers/{transfer['id']}")


def cleanup(api, owned):
    for identifier in owned.get('chatIds',[]):api('DELETE','/api/chats/'+identifier)
    for identifier in owned.get('projectIds',[]):api('DELETE','/api/projects/'+identifier)
