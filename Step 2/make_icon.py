from PIL import Image, ImageDraw
import os
S=1024; im=Image.new('RGBA',(S,S),(0,0,0,0)); d=ImageDraw.Draw(im)
G=(11,107,79,255); W=(238,244,238,255); R=(255,92,66,255)
d.rounded_rectangle((40,40,984,984),210,fill=G)
def fg(d):
    d.rounded_rectangle((350,250,674,850),64,fill=W)       # phone
    d.rounded_rectangle((396,310,628,560),24,fill=G)
    d.ellipse((462,640,562,740),fill=R)
    for r in (150,240): d.arc((512-r,250-r-10,512+r,250+r-10),225,315,fill=W,width=34)
fg(d)
h=os.path.dirname(os.path.abspath(__file__))
im.resize((256,256),3).save(h+'/pc/app.ico',sizes=[(16,16),(24,24),(32,32),(48,48),(256,256)])
os.makedirs(h+'/android/res/drawable-nodpi',exist_ok=True)
a=Image.new('RGBA',(S,S),(0,0,0,0)); fg(ImageDraw.Draw(a))
a.resize((432,432),3).save(h+'/android/res/drawable-nodpi/icon_fg.png')
