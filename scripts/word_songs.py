# Made-up songs to try the lyrics' movement with (no real song's words): word times, held notes, syllables with stops between them, a line right after another, two voices at once, a line of two rows,
# a long break, quick words, both writing directions in a row. In English and Arabic, and each once more with its lines' times only.
#   python scripts/word_songs.py <folder>     then push the files to /sdcard/Android/data/com.abdllh.aura/files/probe and see MusicProbe.kt
import json, sys
def words(t0,parts):
    """parts: (word, seconds[, pause after]) -> words with beginnings and ends"""
    out=[]; t=t0
    for p in parts:
        w,d=p[0],p[1]; gap=p[2] if len(p)>2 else 0
        syl=p[3] if len(p)>3 else None
        e={'t':round(t,3),'e':round(t+d,3),'w':w}
        if syl:
            s=[];u=t
            for x,dd,g in syl: s.append([round(u,3),round(u+dd,3),x]); u+=dd+g
            e['s']=s
        out.append(e); t+=d+gap
    return out
def line(t0,parts):
    w=words(t0,parts)
    return {'time':t0,'end':w[-1]['e'],'text':' '.join(x['w'] for x in w),'words':w}
def song(rtl):
    L=[]
    W=(lambda en,ar: ar if rtl else en)
    L.append(line(3.0,[(W('Lights','نور'),.42),(W('along','على'),.38),(W('the','درب'),.2),(W('harbour','البحر'),.6),(W('road','الطويل'),.9)]))
    # follows at once: the last word is sung right up to the next line
    L.append(line(5.5,[(W('every','وكل'),.35),(W('window','شباك'),.45),(W('turning','صار'),.5),(W('blue','أزرق'),.7)]))
    # a held note, then a short one
    L.append(line(7.5,[(W('and','وأنا'),.3),(W('we','هنا'),.25),(W('wait','أنتظر'),2.6),(W('here','معك'),.5)]))
    # a second voice begins 1.4 s before this one ends
    L.append(line(11.4,[(W('slowly','بالهدوء'),.6),(W('slowly','بالهدوء'),.6),(W('driving','نمشي'),.7),(W('home','للبيت'),1.7)]))
    L.append(line(13.6,[(W('driving','نمشي'),.6),(W('home','للبيت'),.6),(W('again','ثاني'),1.0)]))
    # two rows
    L.append(line(16.2,[(W(a,b),.28) for a,b in zip('there is a long and quiet evening waiting for us by the water'.split(),'فيه مسا طويل وهادي ينتظرنا جنب الموج والهوا البارد يمر بيننا كل ليلة'.split())]))
    # a break of 8 s, then syllables with stops between them
    L.append(line(28.0,[(W('morning','الصباح'),1.4,0,[(W('mor','الـ'),.25,.35),(W('ning','صباح'),.8,0)] if not rtl else None),(W('colours','الألوان'),.8,.4),(W('everything','كلها'),1.5,0,[('ev',.2,.1),('ery',.4,.1),('thing',.7,0)] if not rtl else None)]))
    # quick
    t=33.2
    for a,b in (('one two three four five six seven eight','واحد اثنين ثلاثة أربعة خمسة ستة'),('up and down and round and round we go','فوق وتحت ويمين ويسار ونلف'),('red and green and yellow lights in a row','أحمر وأخضر وأصفر بالصف')):
        w=W(a,b).split(); L.append(line(t,[(x,.15) for x in w])); t=L[-1]['end']
    # both ways in a row, and numbers
    L.append(line(t+.6,[(W('meet','نلتقي'),.4),(W('me','الساعة'),.4),(W('at','9'),.3),(W('9:30','في'),.8),(W('مرحبا','Cafe'),.9),(W('friend','البحر'),1.2)]))
    t=L[-1]['end']
    for i in range(6): L.append(line(t+.3,[(W('and','ثم'),.4),(W('on','نكمل'),.5),(W('it','الدرب'),.3),(W('goes','سوا'),1.1)])); t=L[-1]['end']
    return L,t
OUT=sys.argv[1]
for k,(rtl,title) in {'en':(False,'Harbour Road'),'ar':(True,'درب البحر')}.items():
    L,t=song(rtl)
    d=round(t+8)
    st={'type':'state','id':'probe-'+k,'title':title,'artist':'Test Artist','duration':d,'position':0,'playing':True}
    ly={'type':'lyrics','id':'probe-'+k,'title':title,'synced':True,'lines':L}
    json.dump({'state':st,'lyrics':ly},open(f'{OUT}/{k}.json','w',encoding='utf-8'),ensure_ascii=False)
    # the same with no words' times
    p=[{'time':x['time'],'text':x['text']} for x in L]
    json.dump({'state':{**st,'id':'probe-'+k+'-l','title':title+' 2'},'lyrics':{**ly,'id':'probe-'+k+'-l','title':title+' 2','lines':p}},open(f'{OUT}/{k}-lines.json','w',encoding='utf-8'),ensure_ascii=False)
    print(title,len(L),'lines',d,'s')
