import asyncio,os,subprocess,json,time,sys
from playwright.async_api import async_playwright
CH=os.environ['CH']; bad=[]
def ck(c,m): print('ok ' if c else 'BAD',m); bad.append(m) if not c else None
def pc(n,port,root):
    subprocess.run(f'rm -rf /tmp/lk{n};mkdir -p /tmp/lk{n}/r /tmp/lk{n}/s /tmp/lk{n}/c',shell=True)
    log=open(f'/tmp/lk{n}/log','w'); d=subprocess.Popen(['/tmp/devpc',f'/tmp/lk{n}/c'],env={**os.environ,'PR_PORT':str(port),'PR_ROOT':f'/tmp/lk{n}/r','PR_SAVE':f'/tmp/lk{n}/s'},stdout=log,stderr=log)
    for i in range(50):
        t=open(f'/tmp/lk{n}/log').read()
        if 'UI http' in t: return d,t.split('UI ')[1].split()[0]
        time.sleep(.1)
L=lambda n:open(f'/tmp/lk{n}/log').read()
async def main():
    A,ua=pc('a',47941,0); B,ub=pc('b',47942,0); open('/tmp/lkb/r/Report.txt','w').write('hello from B')
    try:
        async with async_playwright() as pw:
            b=await pw.chromium.launch(executable_path=CH); c=await b.new_context(viewport=dict(width=920,height=780)); a=await c.new_page(); z=await c.new_page(); errs=[]
            for p in (a,z): p.on('pageerror',lambda e:errs.append(str(e))); p.on('console',lambda m:errs.append(m.text) if m.type=='error' else None)
            await a.goto(ua); await z.goto(ub); await z.click('#add'); await z.wait_for_timeout(500); code=await z.inner_text('#code')
            await a.fill('#pccode','short'); await a.click('#pcgo'); await a.wait_for_timeout(300); ck('20 letters' in await a.inner_text('#msg'),'short code explained')
            await a.fill('#pccode',code.lower()); await a.fill('#pcaddr','127.0.0.1:47942'); await a.click('#pcgo'); await a.wait_for_timeout(2600)
            ck('Connected' in await a.inner_text('#pcs'),'added and connected: '+await a.inner_text('#pcs')); ck('can control this one' in await z.inner_text('#list') and not await z.is_visible('text=Set up unlock'),'B shows who can control it')
            ck('No phone has been added' in await a.inner_text('#list'),'A still asks for a phone'); ck(await a.evaluate("[...document.querySelectorAll('button,select')].every(b=>b.scrollWidth<=b.clientWidth+1)"),'nothing cut off')
            await a.locator('#desk').screenshot(path='/tmp/shots/desk_a.png'); await a.screenshot(path='/tmp/shots/desk_full.png',full_page=True); await z.screenshot(path='/tmp/shots/desk_b.png')
            await a.select_option('#pcs select','l'); await a.wait_for_timeout(1300); ck(json.load(open('/tmp/lka/c/config.json'))['devices'][0]['link']['side']=='l','side is kept')
            await a.click('text=Show its screen'); await a.wait_for_timeout(1500); ck(await a.evaluate("document.getElementById('cv').width")==1600 and await a.inner_text('#scrm')=='','screen is shown'); await a.screenshot(path='/tmp/shots/desk_scr.png')
            px=await a.evaluate("[...document.getElementById('cv').getContext('2d').getImageData(1599,899,1,1).data]"); ck(px[3]==255,'whole picture '+str(px))
            bx=await a.locator('#cv').bounding_box(); await a.mouse.move(bx['x']+bx['width']/2,bx['y']+bx['height']/2); await a.mouse.down(); await a.mouse.up(); await a.keyboard.press('Shift+KeyA'); await a.keyboard.press('ArrowLeft'); await a.mouse.wheel(0,100); await a.wait_for_timeout(600); l=L('b')
            ck('ACT at 0 0.50' in l and 'button l true' in l and 'button l false' in l,'click lands in the middle'); ck('raw 16 0 false true' in l and 'raw 65 0 false true' in l and 'raw 16 0 false false' in l and 'raw 37 0 false true' in l,'keys go over'); ck('scroll 0 -120' in l,'wheel')
            await a.keyboard.down('KeyB'); await a.click('#scrx'); await a.wait_for_timeout(1200); ck('raw 66 0 false false' in L('b'),'held key is let go'); ck('ACT at 1' in L('b') or await a.evaluate('S.n')==1,'next screen')
            await a.click('#scrc'); ck(not await a.is_visible('#scr'),'screen closes')
            await a.click('#look'); await a.click('text=Documents'); await a.click('text=Report.txt'); await a.click('#fcopy'); await a.wait_for_timeout(1300); ck(os.path.exists('/tmp/lka/s/Report.txt'),'file copied from B')
            await a.set_input_files('#pickf',files=[dict(name='From A.txt',mimeType='text/plain',buffer=b'hi')]); await a.wait_for_timeout(1000); ck(open('/tmp/lkb/s/From A.txt').read()=='hi','file sent to B')
            await a.click('#pcs >> text=Remove'); await a.click('text=Remove this PC?'); await a.wait_for_timeout(1300); ck(await a.inner_text('#pcs')=='','removed'); ck(not errs,'no page errors '+str(errs)); await b.close()
    finally: A.kill(); B.kill()
    print('ALL OK' if not bad else 'FAILED'); sys.exit(bool(bad))
asyncio.run(main())
