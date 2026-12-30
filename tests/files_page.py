# The PC page's Files section with a connected stand-in phone. Run by files_page.sh.
import asyncio, os, sys
from playwright.async_api import async_playwright
U=sys.argv[1]; bad=[]
def ck(c,m): print('ok  ' if c else 'FAIL',m); c or bad.append(m)
async def main():
    async with async_playwright() as pw:
        b=await pw.chromium.launch(executable_path=os.environ.get('CH')); p=await b.new_page(viewport=dict(width=920,height=1000)); errs=[]; p.on('pageerror',lambda e:errs.append(str(e))); p.on('console',lambda m:errs.append(m.text) if m.type=='error' else None)
        await p.goto(U); await p.wait_for_function("()=>!document.getElementById('send').disabled")
        for n,t in (('hello.txt','hi'),('ছবি.txt','bn')): open('/tmp/df/'+n,'w').write(t)
        await p.set_input_files('#pickf',['/tmp/df/hello.txt','/tmp/df/ছবি.txt']); await p.wait_for_function("()=>document.getElementById('msg').textContent.includes('2 files are on')"); g='/tmp/df/phone/Download/Phone Remote/'; ck(open(g+'hello.txt').read()=='hi' and open(g+'ছবি.txt').read()=='bn','sends chosen files')
        for n in ('once1.txt','once2.txt','once3.txt'): open('/tmp/df/'+n,'w').write(n)
        await p.set_input_files('#pickf',['/tmp/df/once1.txt','/tmp/df/once2.txt','/tmp/df/once3.txt']); await p.wait_for_function("()=>document.querySelectorAll('.redo').length===3"); await p.screenshot(path='/tmp/shots/pc_retry.png',full_page=True); await p.click('[aria-label="Retry once2.txt"]'); await p.wait_for_function("()=>document.querySelectorAll('.redo').length===2"); ck(open(g+'once2.txt').read()=='once2.txt','retry icon sends one file again'); ck('2 files' in await p.inner_text('#redo'),'Retry all counts'); await p.click('#redo'); await p.wait_for_function("()=>document.querySelectorAll('.redo').length===0"); ck(open(g+'once1.txt').read()=='once1.txt' and open(g+'once3.txt').read()=='once3.txt' and await p.is_hidden('#redo'),'Retry all sends the rest'); ck(await p.locator('#moves .it').count()==5,'no extra lines')
        await p.click('#look'); await p.click('#flist >> text=Phone storage'); await p.click('#flist >> text=DCIM'); await p.check('#flist input >> nth=0'); await p.check('#flist input >> nth=1'); await p.wait_for_timeout(1200); await p.screenshot(path='/tmp/shots/pc_files.png',full_page=True); await p.click('#fcopy'); await p.wait_for_function("()=>document.querySelectorAll('#moves .it').length===7"); await p.wait_for_timeout(300); ck(open('/tmp/df/save/p1.jpg').read()=='photo' and open('/tmp/df/save/p2.jpg').read()=='photo2','copies from the phone')
        ck(await p.is_visible('text=Stop syncing'),'shows the synced folder'); await p.click('text=Stop syncing'); await p.wait_for_timeout(1300); ck(await p.locator('text=Stop syncing').count()==0,'sync can be stopped here')
        await p.wait_for_timeout(300); await p.screenshot(path='/tmp/shots/pc_files2.png',full_page=True); ck(not errs,'no page errors '+str(errs)); await b.close()
    print('ALL OK' if not bad else 'FAILED')
asyncio.run(main())
