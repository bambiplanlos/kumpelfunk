#!/usr/bin/env python
"""Zeichnet die Sticker und legt sie als WebP in die App. Aufruf: python tools/sticker-bilder.py
Braucht Pillow und Microsoft Edge. Die Reihenfolge von NAMEN ist die von ST und von Sticker.kt. Ein Name bleibt für immer."""
import os, subprocess, tempfile
from PIL import Image

NAMEN = """glueck_auf alles_klar haha feierabend gute_nacht hab_dich_lieb danke oh_nein hae grrr alles_gute beste_kumpels
guten_morgen mahlzeit prost unterwegs ruf_mich_an wo_bist_du keine_lust psst super tut_mir_leid wochenende piep
ins_all wahnsinn montag bin_weg magisch feuer_frei buuuh zur_stelle""".split()
B, H, SPALTEN = 432, 483, 8

K='#2a1b14'  # Kontur
def st(d,w=5,c=K,f='none'): return f'<path d="{d}" fill="{f}" stroke="{c}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"/>'
P={'N':dict(coat='#3f7d4e',dark='#2f6140',hair='#8a5a35'),'U':dict(coat='#3a67a8',dark='#2b4f86',hair='#c9622e')}
SK='#f6c49a'
EY={'auf':'<circle cx="84" cy="98" r="5.5" fill="#2a1b14"/><circle cx="116" cy="98" r="5.5" fill="#2a1b14"/><circle cx="86" cy="96" r="1.8" fill="#fff"/><circle cx="118" cy="96" r="1.8" fill="#fff"/>',
 'froh':st('M76 100q8-11 16 0M108 100q8-11 16 0'),'zu':st('M76 97q8 9 16 0M108 97q8 9 16 0'),
 'wut':st('M73 86l19 8M127 86l-19 8')+'<circle cx="85" cy="100" r="5" fill="#2a1b14"/><circle cx="115" cy="100" r="5" fill="#2a1b14"/>',
 'trau':st('M74 91l15-6M126 91l-15-6',4)+'<circle cx="84" cy="100" r="5.5" fill="#2a1b14"/><circle cx="116" cy="100" r="5.5" fill="#2a1b14"/>',
 'hae':st('M74 88q9-7 18-1M108 80q9-8 18 0',4)+'<circle cx="84" cy="100" r="5" fill="#2a1b14"/><circle cx="116" cy="97" r="7" fill="#2a1b14"/><circle cx="118" cy="95" r="2" fill="#fff"/>'}
MO={'lach':'<path d="M82 119h36q-2 22-18 22t-18-22z" fill="#7c2323" stroke="#2a1b14" stroke-width="4" stroke-linejoin="round"/><path d="M90 135q10-8 20 0-4 6-10 6t-10-6z" fill="#f0787a"/>',
 'smile':st('M87 121q13 12 26 0',4.5),'weg':st('M88 129q12-11 24 0',4.5),'o':'<ellipse cx="100" cy="127" rx="6" ry="7" fill="#7c2323" stroke="#2a1b14" stroke-width="4"/>','grr':'<rect x="86" y="120" width="28" height="12" rx="4" fill="#fff" stroke="#2a1b14" stroke-width="4"/><path d="M95 120v12M105 120v12" stroke="#2a1b14" stroke-width="3"/>','schief':st('M88 127q10 2 22-6',4.5)}
def arm(d,w,hx,hy): # Ärmel mit Hand
    return st(d,25)+st(d,17,P[w]['coat'])+f'<circle cx="{hx}" cy="{hy}" r="12" fill="{SK}" stroke="{K}" stroke-width="4"/>'
def fig(w,e,m,back_='',front=''):
    c=P[w]
    body=f'<path d="M48 214q-2-62 52-62t52 62z" fill="{c["coat"]}" stroke="{K}" stroke-width="5"/><path d="M100 156v56" stroke="{c["dark"]}" stroke-width="5"/><circle cx="109" cy="176" r="3.6" fill="#f0c04a"/><circle cx="109" cy="194" r="3.6" fill="#f0c04a"/>'
    ears=f'<circle cx="57" cy="102" r="9" fill="{SK}" stroke="{K}" stroke-width="4"/><circle cx="143" cy="102" r="9" fill="{SK}" stroke="{K}" stroke-width="4"/>'
    face=f'<circle cx="100" cy="104" r="43" fill="{SK}" stroke="{K}" stroke-width="5"/><circle cx="72" cy="112" r="7" fill="#ef8f76" opacity=".65"/><circle cx="128" cy="112" r="7" fill="#ef8f76" opacity=".65"/>'
    if w=='N': hair=f'<path d="M57 106q-3 58 43 62 46-4 43-62-6 11-22 8-21-7-42 0-16 3-22-8z" fill="{c["hair"]}" stroke="{K}" stroke-width="5" stroke-linejoin="round"/>'; must=''
    else: hair=''; must=f'<path d="M100 113q-9-6-18-1-7 4-13 1 5 12 18 10 9-1 13-5 4 4 13 5 13 2 18-10-6 3-13-1-9-5-18 1z" fill="{c["hair"]}" stroke="{K}" stroke-width="3.5" stroke-linejoin="round"/>'
    dy=0 if w=='N' else 4
    mouth=f'<g transform="translate(0 {dy})">{MO[m]}</g>'
    nose=f'<ellipse cx="100" cy="108" rx="8" ry="6.5" fill="#eda57a" stroke="{K}" stroke-width="3.5"/>'
    hat=f'<path d="M58 80q0-46 42-46t42 46z" fill="#c9753d" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><path d="M70 70q3-25 22-29" stroke="#eeb182" stroke-width="6" fill="none" stroke-linecap="round"/><rect x="48" y="74" width="104" height="12" rx="6" fill="#a85a2a" stroke="{K}" stroke-width="5"/><circle cx="100" cy="58" r="12" fill="#ffe98a" stroke="{K}" stroke-width="5"/><circle cx="97" cy="55" r="3.5" fill="#fff"/>'
    return back_+body+ears+face+hair+EY[e]+mouth+must+nose+hat+front
HZ='M0 14C-26-4-22-26-9-26-3-26 0-20 0-17 0-20 3-26 9-26 22-26 26-4 0 14z'
def herz(x,y,s,c='#e8434f'): return f'<path transform="translate({x} {y}) scale({s})" d="{HZ}" fill="{c}" stroke="{K}" stroke-width="{4.5/s}" stroke-linejoin="round"/>'
lampe=f'<g transform="translate(172 52)">{st("M-9-14q9-16 18 0",4)}<rect x="-12" y="-14" width="24" height="7" rx="3" fill="#c9753d" stroke="{K}" stroke-width="4"/><rect x="-10" y="-7" width="20" height="24" fill="#ffe98a" stroke="{K}" stroke-width="4"/><path d="M0 12q-7-7 0-15 7 8 0 15z" fill="#f59331"/><rect x="-13" y="17" width="26" height="8" rx="3" fill="#c9753d" stroke="{K}" stroke-width="4"/></g>'
daumen=f'<g transform="translate(164 138)"><path d="M-14-6h9l7-22q11 0 8 14l-1 8h13q7 1 5 8l-4 20q-2 6-8 6h-29z" fill="{SK}" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><path d="M12 8h13M11 17h12" stroke="{K}" stroke-width="3"/></g>'
traene=lambda x,y,s=1:f'<path transform="translate({x} {y}) scale({s})" d="M0-12q11 14 0 20-11-6 0-20z" fill="#62b8f2" stroke="{K}" stroke-width="3.5"/>'
becher=f'<g transform="translate(160 158)">{st("M15-8q15 0 13 12t-15 11",5)}<path d="M-17-16h33v31q0 7-7 7h-19q-7 0-7-7z" fill="#f4efe6" stroke="{K}" stroke-width="5"/><path d="M-9-27q-5-7 1-13M4-27q-5-7 1-13" stroke="#fff" stroke-width="5" fill="none" stroke-linecap="round"/><path d="M-9-27q-5-7 1-13M4-27q-5-7 1-13" stroke="#9aa3b5" stroke-width="3" fill="none" stroke-linecap="round"/></g>'
blume='<g transform="translate(160 122)">'+st('M0 10v42M0 36q14-2 16-13',5,'#3f8a3f')+''.join(f'<circle cx="{x}" cy="{y}" r="9" fill="#ff8fb1" stroke="{K}" stroke-width="3.5"/>' for x,y in[(0,-13),(12,-4),(8,10),(-8,10),(-12,-4)])+f'<circle r="8" fill="#ffd95a" stroke="{K}" stroke-width="3.5"/></g>'
torte=f'<g transform="translate(100 186)"><rect x="-46" y="-14" width="92" height="36" rx="8" fill="#f7d9b0" stroke="{K}" stroke-width="5"/><path d="M-46-6q0-12 10-12h72q10 0 10 12-9 12-18 0-9 14-18 0-10 12-20 0-9 14-18 0-9 12-18 0z" fill="#ff8fb1" stroke="{K}" stroke-width="4"/>'+''.join(f'<rect x="{x-3}" y="-36" width="6" height="19" fill="#7cc7f5" stroke="{K}" stroke-width="3"/><path d="M{x}-52q7 9 0 14-7-5 0-14z" fill="#ffb02e" stroke="{K}" stroke-width="2.5"/>' for x in(-24,0,24))+'</g>'
konf=''.join(f'<rect x="{x}" y="{y}" width="9" height="9" rx="2" transform="rotate({r} {x} {y})" fill="{c}" stroke="{K}" stroke-width="2"/>' for x,y,r,c in[(22,40,20,'#f0c04a'),(34,82,50,'#62b8f2'),(168,34,10,'#ff8fb1'),(176,78,40,'#6cc26c'),(20,122,70,'#ff8fb1'),(180,120,25,'#f0c04a')])
mond=f'<path d="M172 22a26 26 0 1 0 14 42 22 22 0 0 1-14-42z" fill="#ffe07a" stroke="{K}" stroke-width="4.5" stroke-linejoin="round"/>'
zz=f'<g font-family="Segoe UI" font-weight="900" fill="#62b8f2" stroke="{K}" stroke-width="5" paint-order="stroke" stroke-linejoin="round"><text x="18" y="72" font-size="34">Z</text><text x="38" y="40" font-size="25">z</text></g>'
fz=f'<text x="150" y="58" font-family="Segoe UI" font-weight="900" font-size="58" fill="#ffd34d" stroke="{K}" stroke-width="8" paint-order="stroke" stroke-linejoin="round">?</text>'
def puff(x,y,m):
    k=[(0,0,11),(13*m,-10,13),(25*m,2,10),(12*m,7,10)]
    return ''.join(f'<circle cx="{x+a}" cy="{y+b}" r="{r+4}" fill="{K}"/>' for a,b,r in k)+''.join(f'<circle cx="{x+a}" cy="{y+b}" r="{r}" fill="#eef1f7"/>' for a,b,r in k)
dampf=puff(40,84,-1)+puff(160,84,1)
L2=lambda w:arm('M62 176q-22 8-20 30',w,42,204); R2=lambda w:arm('M138 176q22 8 20 30',w,158,204)
beide=f'<g transform="translate(-24 34) scale(.84)">{fig("N","froh","lach")}</g><g transform="translate(56 34) scale(.84)">{fig("U","froh","lach")}</g>{herz(100,42,.85)}'
ST=[('Glück auf!',fig('N','auf','lach',arm('M136 178q34-14 36-84','N',172,90),lampe)),
('Alles klar!',fig('U','froh','smile','',arm('M136 184q12 2 20-14','U',152,160)+daumen)),
('Haha!',fig('N','froh','lach','',traene(56,104,1.1)+traene(144,104,1.1))),
('Feierabend!',fig('U','zu','smile','',arm('M62 186q20 20 66-10','U',136,172)+becher)),
('Gute Nacht',fig('N','zu','o',mond,zz)),
('Hab dich lieb',fig('U','froh','smile','',arm('M56 188q10 14 26 6','U',76,190)+arm('M144 188q-10 14-26 6','U',124,190)+herz(100,186,1.35))),
('Danke!',fig('N','froh','smile','',blume+arm('M134 190q10 2 22-14','N',160,170))),
('Oh nein …',fig('U','trau','weg','',traene(76,120,1.1))),
('Hä?',fig('N','hae','schief','',fz)),
('Grrr!',fig('U','wut','grr',dampf)),
('Alles Gute!',fig('N','froh','lach','',konf+torte)),
('Beste Kumpels',beide)]
EY['stern']=''.join(f'<path transform="translate({x} 98)" d="M0-13 3.5-4.5 13-4 5.5 2 8 11 0 6-8 11-5.5 2-13-4-3.5-4.5z" fill="#ffd34d" stroke="{K}" stroke-width="3.5" stroke-linejoin="round"/>' for x in(82,118))
EY['brille']=f'<path d="M66 90h68v6q0 16-15 16t-16-14h-6q-1 14-16 14t-15-16z" fill="#1c2233" stroke="{K}" stroke-width="4" stroke-linejoin="round"/><path d="M74 97l7-4M110 97l7-4" stroke="#8fb4ff" stroke-width="3.5" stroke-linecap="round"/>'
EY['muede']=st('M76 99h17M107 99h17')+st('M77 108q8 4 15 0M108 108q8 4 15 0',3)
sonne=f'<g transform="translate(168 44)">'+''.join(f'<path d="M0-22v-9" transform="rotate({a})" stroke="{K}" stroke-width="10" stroke-linecap="round"/><path d="M0-22v-9" transform="rotate({a})" stroke="#ffc93c" stroke-width="5" stroke-linecap="round"/>' for a in range(0,360,45))+f'<circle r="17" fill="#ffd95a" stroke="{K}" stroke-width="4.5"/></g>'
stulle=f'<g transform="translate(150 168) rotate(-14)"><path d="M-26 8q-8-26 26-26t26 26z" fill="#d99a55" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><path d="M-29 8q7 9 15 1 7 9 14 0 8 9 15 0 7 8 14-1" fill="#7cc15c" stroke="{K}" stroke-width="4" stroke-linejoin="round"/><path d="M-26 16h52q0 11-11 11h-30q-11 0-11-11z" fill="#e6ad6a" stroke="{K}" stroke-width="5" stroke-linejoin="round"/></g>'
bier=f'<g transform="translate(164 112)">{st("M17-8q17 0 15 16t-15 14",6)}<path d="M-18-18h35v48h-35z" fill="#ffc23d" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><path d="M-7-4v24M6-4v24" stroke="#e59a1c" stroke-width="4" stroke-linecap="round"/><path d="M-23-16q-4-13 9-13 4-11 15-6 12-5 15 6 11 1 6 13-5 8-11 1-6 8-12 0-6 8-12 0-6 6-10-1z" fill="#fff" stroke="{K}" stroke-width="4.5" stroke-linejoin="round"/></g>'
hunt=f'<path d="M30 154h140l-14 46H44z" fill="#8a93a6" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><path d="M26 152h148" stroke="{K}" stroke-width="13" stroke-linecap="round"/><path d="M27 152h146" stroke="#aab3c6" stroke-width="5" stroke-linecap="round"/><path d="M74 164l5 30M126 164l-5 30" stroke="#5f687b" stroke-width="5" stroke-linecap="round"/>'+''.join(f'<circle cx="{x}" cy="200" r="12" fill="#4a5163" stroke="{K}" stroke-width="5"/>' for x in(66,134))+st('M4 120h20M-2 138h20M6 102h14',6,'#9fd0ff')
handyS=f'<g transform="translate(160 106) rotate(12)"><rect x="-12" y="-24" width="24" height="48" rx="6" fill="#2b3350" stroke="{K}" stroke-width="5"/><rect x="-7" y="-16" width="14" height="28" rx="2" fill="#8be6ff"/></g>'+st('M182 84q9 10 6 24M192 76q13 16 8 38',5,'#62b8f2')
lupe=f'<g transform="translate(150 96)"><path d="M14 16l17 24" stroke="{K}" stroke-width="15" stroke-linecap="round"/><path d="M15 18l15 21" stroke="#c9753d" stroke-width="7" stroke-linecap="round"/><circle r="23" fill="#bfe8ff" fill-opacity=".8" stroke="{K}" stroke-width="5.5"/><path d="M-12-5q3-9 12-10" stroke="#fff" stroke-width="5" fill="none" stroke-linecap="round"/></g>'
bruch=f'<g transform="translate(160 150)">{herz(0,0,1.25,"#e8434f")}<path d="M-1-22l-7 11 12 5-8 12 4 9" fill="none" stroke="{K}" stroke-width="5" stroke-linejoin="round" stroke-linecap="round"/></g>'
finger=f'<g transform="translate(108 128)"><rect x="-6" y="-14" width="12" height="32" rx="6" fill="{SK}" stroke="{K}" stroke-width="4"/><circle cx="3" cy="24" r="13" fill="{SK}" stroke="{K}" stroke-width="4.5"/></g>'
funkel=''.join(f'<path transform="translate({x} {y}) scale({q})" d="M0-14 4-4 14 0 4 4 0 14-4 4-14 0-4-4z" fill="#ffe07a" stroke="{K}" stroke-width="4" stroke-linejoin="round"/>' for x,y,q in[(28,58,1.1),(174,52,1.3),(20,120,.8),(182,112,.9)])
noten=f'<g fill="#62b8f2" stroke="{K}" stroke-width="4" stroke-linejoin="round"><path d="M168 74V40l20-6v34" fill="none" stroke-width="6"/><circle cx="161" cy="76" r="8"/><circle cx="181" cy="70" r="8"/></g>'
vogel=f'<path d="M60 176l-34 20 10-30z" fill="#e8a91f" stroke="{K}" stroke-width="5" stroke-linejoin="round"/>{st("M88 196v14M112 196v14",6,"#e07b2a")}<ellipse cx="100" cy="136" rx="52" ry="62" fill="#ffd34d" stroke="{K}" stroke-width="5"/><ellipse cx="106" cy="160" rx="30" ry="32" fill="#fff0b0"/><path d="M58 138q-4 38 28 40 8-22-4-40z" fill="#f2b526" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><circle cx="84" cy="106" r="6.5" fill="{K}"/><circle cx="124" cy="106" r="6.5" fill="{K}"/><circle cx="86" cy="104" r="2.2" fill="#fff"/><circle cx="126" cy="104" r="2.2" fill="#fff"/><path d="M92 114h26l-13 9z" fill="#f08a2c" stroke="{K}" stroke-width="4" stroke-linejoin="round"/><path d="M95 122h20l-10 14z" fill="#d96a1c" stroke="{K}" stroke-width="4" stroke-linejoin="round"/><circle cx="70" cy="119" r="7" fill="#ff9d6b" opacity=".7"/><circle cx="138" cy="119" r="7" fill="#ff9d6b" opacity=".7"/><path d="M62 88q0-40 40-40t40 40z" fill="#c9753d" stroke="{K}" stroke-width="5" stroke-linejoin="round"/><rect x="54" y="82" width="96" height="11" rx="5.5" fill="#a85a2a" stroke="{K}" stroke-width="5"/><circle cx="102" cy="68" r="10" fill="#ffe98a" stroke="{K}" stroke-width="5"/>'
ST+=[('Guten Morgen!',fig('U','froh','lach',sonne,arm('M62 180q-24-4-34-44','U',27,128))),
('Mahlzeit!',fig('N','froh','lach','',arm('M62 188q22 22 60 0','N',124,184)+stulle)),
('Prost!',fig('U','froh','lach','',arm('M136 182q20 0 22-34','U',158,144)+bier)),
('Bin unterwegs',f'<g transform="translate(0 -14)">{fig("N","auf","lach")}</g>'+hunt),
('Ruf mich an',fig('U','auf','smile','',arm('M138 184q24-10 22-46','U',160,130)+handyS)),
('Wo bist du?',fig('N','hae','o','',arm('M134 192q34-8 46-42','N',180,142)+lupe)),
('Keine Lust',fig('U','muede','weg','',arm('M64 186q22 18 58 4','U',124,188)+arm('M136 180q-22 22-58 10','U',76,192))),
('Psst!',fig('N','auf','smile','',arm('M138 186q-2-16-22-26','N',112,154)+finger)),
('Super!',fig('U','stern','lach',funkel,arm('M136 184q12 2 20-14','U',152,160)+daumen)),
('Tut mir leid',fig('N','trau','weg','',bruch)),
('Wochenende!',fig('U','brille','smile',sonne.replace('168 44','30 50'),arm('M138 180q30-6 38-50','U',177,122))),
('Piep!',vogel+noten)]
def ohne(w,e,m):
    f=fig(w,e,m); i=f.index('<path d="M58 80q0-46'); return f[:i],f[i:]
OL=f'stroke="{K}" stroke-width="5" stroke-linejoin="round" stroke-linecap="round"'
EY['x']=''.join(st(f'M{x-7} 91l14 14M{x+7} 91l-14 14',5) for x in(83,117))
EY['maske']=f'<path d="M58 88q20-8 42 0 22-8 42 0-2 22-22 22-13 0-20-10-7 10-20 10-20 0-22-22z" fill="#d23b45" stroke="{K}" stroke-width="4.5" stroke-linejoin="round"/><ellipse cx="82" cy="98" rx="8" ry="6.5" fill="#fff"/><ellipse cx="118" cy="98" rx="8" ry="6.5" fill="#fff"/><circle cx="84" cy="98" r="4" fill="{K}"/><circle cx="116" cy="98" r="4" fill="{K}"/>'
def stern(x,y,q,c='#ffe07a'): return f'<path transform="translate({x} {y}) scale({q})" d="M0-14 4-4 14 0 4 4 0 14-4 4-14 0-4-4z" fill="{c}" stroke="{K}" stroke-width="4" stroke-linejoin="round"/>'
# 1 Weltall
a=fig('N','auf','lach').replace(P['N']['coat'],'#e9edf5').replace(P['N']['dark'],'#aeb8cc')
all_=f'<g transform="translate(168 48)"><circle r="17" fill="#e58a5a" {OL}/><path d="M-27 9q27 9 54-17" fill="none" stroke="{K}" stroke-width="10" stroke-linecap="round"/><path d="M-27 9q27 9 54-17" fill="none" stroke="#ffd95a" stroke-width="4.5" stroke-linecap="round"/></g>'+stern(22,60,1)+stern(28,118,.7)+f'<g transform="translate(0 12) scale(1 .97)">{a}<ellipse cx="100" cy="98" rx="62" ry="69" fill="#a9dcff" fill-opacity=".1" stroke="{K}" stroke-width="6"/><path d="M54 74q8-24 28-32" fill="none" stroke="#fff" stroke-width="7" stroke-linecap="round"/><rect x="58" y="160" width="84" height="13" rx="6.5" fill="#c9753d" {OL}/></g>'
# 2 Kopf platzt
b0,h0=ohne('U','auf','lach')
boom=f'<path d="M100 74 60 78 72 60 42 54 66 40 48 18 78 26 84 4 100 22 116 4 122 26 152 18 134 40 158 54 128 60 140 78z" fill="#ff8a2b" {OL}/><path d="M100 72 78 72 84 58 68 50 84 44 80 30 94 36 100 24 106 36 120 30 116 44 132 50 116 58 122 72z" fill="#ffe14d"/>'
platz=f'<g transform="translate(0 22) scale(1 .92)">{boom}{b0}</g><g transform="translate(112 -22) rotate(24) scale(.56)">{h0}</g>'+stern(28,92,.7)+stern(174,100,.8)
# 3 Zombie
z=fig('N','x','grr').replace(SK,'#a8cf8a').replace('#eda57a','#8cb56e').replace('#ef8f76','#7d9c5a').replace(P['N']['coat'],'#6b6f7c').replace(P['N']['dark'],'#50545f')
z+=''.join(st(f'M{x} {y}q10 6 30 0',23)+st(f'M{x} {y}q10 6 30 0',15,'#6b6f7c')+f'<circle cx="{x+36}" cy="{y}" r="11" fill="#a8cf8a" stroke="{K}" stroke-width="4"/>' for x,y in[(124,172),(112,194)])+f'<g transform="translate(170 52) rotate(10)"><rect x="-19" y="-19" width="38" height="38" rx="5" fill="#fff" {OL}/><path d="M-19-7v-7q0-5 5-5h28q5 0 5 5v7z" fill="#e8434f" stroke="{K}" stroke-width="4"/><text y="14" text-anchor="middle" font-family="Segoe UI" font-weight="900" font-size="17" fill="{K}">MO</text></g>'
# 4 Ufo
ufo=f'<path d="M74 66 34 210h132L126 66z" fill="#c8ff8a" fill-opacity=".75" stroke="{K}" stroke-width="4"/><g transform="translate(52 88) rotate(-9 50 60) scale(.5)">{arm("M62 176q-34-10-40-56","U",22,116)}{arm("M138 176q34-10 40-56","U",178,116)}{fig("U","auf","o")}</g><path d="M68 42q0-32 32-32t32 32z" fill="#a9e6ff" {OL}/><circle cx="100" cy="32" r="12" fill="#8fdc6a" stroke="{K}" stroke-width="3.5"/><ellipse cx="95" cy="32" rx="3" ry="4.5" fill="{K}"/><ellipse cx="105" cy="32" rx="3" ry="4.5" fill="{K}"/><ellipse cx="100" cy="54" rx="68" ry="18" fill="#98a3bd" {OL}/>'+''.join(f'<circle cx="{x}" cy="{y}" r="5.5" fill="{c}" stroke="{K}" stroke-width="3"/>' for x,y,c in[(50,54,'#ff8fb1'),(76,61,'#ffd34d'),(100,63,'#8be6ff'),(124,61,'#ffd34d'),(150,54,'#ff8fb1')])
# Helm zum Aufsetzen
def helm(x,y,q,d=0): return f'<g transform="translate({x} {y}) rotate({d}) scale({q}) translate(-100 -80)">{h0}</g>'
# 5 Grubeneinhorn
def bogen(): return ''.join(f'<path d="M150 {206-i*0}q-4-{120-i*12} {-40+i*4}-{134-i*12}" fill="none" stroke="{c}" stroke-width="11" stroke-linecap="round" transform="translate({26-i*10} 0)"/>' for i,c in enumerate(['#ff6b7a','#ffb13d','#ffe14d','#6fd08a','#62b8f2','#b48cff']))
horn=bogen()+f'<path d="M84 212q-6-50 14-70l50 4q10 30 6 66z" fill="#fff" {OL}/><path d="M70 84q30-26 62-2 20 24 14 66-30 18-50 2l-36 8q-24 4-28-16-2-16 16-24z" fill="#fff" {OL}/><path d="M34 134q-4 20 20 24 16-2 22-8 2-20-18-28-16 2-24 12z" fill="#ffc4d6" stroke="{K}" stroke-width="4.5" stroke-linejoin="round"/><circle cx="48" cy="138" r="3.5" fill="{K}"/>{st("M52 150q8 2 14-3",3.5)}<path d="M132 74q36 14 26 52 16 14 4 40-20 2-24-22-16-30-6-70z" fill="#b48cff" {OL}/><ellipse cx="88" cy="110" rx="6.5" ry="9" fill="{K}"/><circle cx="90" cy="106" r="2.6" fill="#fff"/><path d="M76 72 60 18l34 46z" fill="#ffd34d" {OL}/><path d="M67 42l12-4M71 56l15-6" stroke="{K}" stroke-width="3.5"/>'+helm(112,80,.62,10)+stern(24,60,1)+stern(24,96,.6,'#ff8fb1')
# 6 Kupferdrache
drache=f'<path d="M140 130q20-58 50-52-8 12 0 22-12 2-10 16-12 0-12 14z" fill="#e5a06a" {OL}/><path d="M70 212q-6-64 36-70 46 4 46 70z" fill="#c9652f" {OL}/><path d="M88 212q-2-40 20-44 22 6 22 44z" fill="#f6cf9a"/><path d="M90 182h38M88 198h42" stroke="#c98a52" stroke-width="4"/><path d="M152 78l16-4-6 16 14 4-12 12 8 12-18 2z" fill="#f0b04a" {OL}/><path d="M74 88q12-30 48-28 38 4 38 44 0 38-38 42-22 2-34-8l-26-2q-14-4-12-20 4-22 24-28z" fill="#d9743a" {OL}/><circle cx="62" cy="108" r="3.5" fill="{K}"/><ellipse cx="104" cy="94" rx="11" ry="13" fill="#fff" stroke="{K}" stroke-width="4"/><ellipse cx="101" cy="96" rx="4" ry="7" fill="{K}"/>{st("M92 78l20 4",5)}<path d="M56 126q20 8 48 2" fill="none" {OL}/><path d="M70 129l4 9 5-8M86 130l4 8 5-8" fill="#fff" stroke="{K}" stroke-width="3" stroke-linejoin="round"/><path d="M54 128q-30-8-58 14 14 0 18 8-12 6-16 18 20-8 30 0 2-12 12-10 16-6 14-30z" fill="#ff8a2b" {OL}/><path d="M48 136q-20 0-32 12 10 2 12 8 8-4 14 0 8-8 6-20z" fill="#ffe14d"/>'+helm(122,70,.66,8)
# 7 Geist
geist=f'<path d="M46 208V112q0-58 54-58t54 58v96q-9-16-18-2-9 14-18 0-9-14-18 0-9 14-18 0-9-14-18 2-9 8-18-8z" fill="#eef3ff" {OL}/><path d="M48 142q-26-2-28-28 12-2 30 8M152 142q26-2 28-28-12-2-30 8" fill="#eef3ff" {OL}/><ellipse cx="82" cy="112" rx="9" ry="12" fill="{K}"/><ellipse cx="118" cy="112" rx="9" ry="12" fill="{K}"/><circle cx="85" cy="107" r="3.5" fill="#fff"/><circle cx="121" cy="107" r="3.5" fill="#fff"/><ellipse cx="100" cy="146" rx="13" ry="17" fill="#3b3f63" stroke="{K}" stroke-width="4"/><path d="M92 156q8-8 16 0-8 10-16 0z" fill="#ff8fb1"/><circle cx="66" cy="130" r="7" fill="#ffb3c9"/><circle cx="134" cy="130" r="7" fill="#ffb3c9"/>'+helm(100,82,1)+st('M14 74q-8 10 0 20M186 74q8 10 0 20',5,'#b48cff')
# 8 Superheld
held=f'<path d="M62 158Q20 168 4 210q20-10 32 0 12-10 24 0h84q12-10 22 0 12-10 30-4-14-40-58-48z" fill="#d23b45" {OL}/>'+fig('U','maske','smile','',arm('M138 176q36-14 38-80','U',176,90)+f'<path d="M84 172h32l8 11-24 24-24-24z" fill="#ffd34d" stroke="{K}" stroke-width="4.5" stroke-linejoin="round"/><text x="100" y="194" text-anchor="middle" font-family="Segoe UI" font-weight="900" font-size="20" fill="#d23b45">K</text>')
ST+=[('Ab ins All!',all_),('Wahnsinn!',platz),('Montag …',z),('Bin dann weg',ufo),('Magisch!',horn),('Feuer frei!',drache),('Buuuh!',geist),('Bin zur Stelle',held)]
n=[0]
def stick(i,s):
    t,g=ST[i]; n[0]+=1; k=f'o{n[0]}'; fs=27 if len(t)<12 else 22
    return f'<svg class="stk" width="{s}" height="{s*1.12:.0f}" viewBox="-6 6 212 237"><defs><filter id="{k}" x="-15%" y="-15%" width="130%" height="130%"><feMorphology in="SourceAlpha" operator="dilate" radius="5" result="d"/><feFlood flood-color="#fff"/><feComposite in2="d" operator="in" result="w"/><feMerge><feMergeNode in="w"/><feMergeNode in="SourceGraphic"/></feMerge></filter><clipPath id="c{k}"><rect x="-20" y="-20" width="240" height="233"/></clipPath></defs><g filter="url(#{k})"><g clip-path="url(#c{k})">{g}</g><text x="100" y="229" text-anchor="middle" font-family="Segoe UI" font-weight="900" font-size="{fs}" fill="#ffd34d" stroke="{K}" stroke-width="7" paint-order="stroke" stroke-linejoin="round">{t}</text></g></svg>'

def main():
    assert len(ST) == len(NAMEN) == len(set(NAMEN)) == 32
    hier = os.path.dirname(os.path.abspath(__file__))
    ziel = os.path.join(hier, '../app/src/main/res/drawable-nodpi')
    os.makedirs(ziel, exist_ok=True)
    zellen = ''.join(f'<div style="left:{i % SPALTEN * B}px;top:{i // SPALTEN * H}px">{stick(i, B)}</div>' for i in range(len(ST)))
    html = f'<!doctype html><meta charset=utf-8><style>html,body{{margin:0;background:transparent}}div{{position:absolute;width:{B}px;height:{H}px;overflow:hidden}}svg{{display:block;width:{B}px;height:{H}px}}</style>{zellen}'
    edge = os.environ.get('EDGE', 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe')
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
        seite, bild = os.path.join(tmp, 's.html'), os.path.join(tmp, 's.png')
        with open(seite, 'w', encoding='utf-8') as f: f.write(html)
        subprocess.run([edge, '--headless', '--disable-gpu', '--hide-scrollbars', '--default-background-color=00000000', '--force-device-scale-factor=1',
                        f'--window-size={B * SPALTEN},{H * 4}', f'--user-data-dir={tmp}/edge', f'--screenshot={bild}', 'file:///' + seite.replace(os.sep, '/')],
                       check=True, stderr=subprocess.DEVNULL, timeout=120)
        blatt = Image.open(bild).convert('RGBA')
    summe = 0
    for i, name in enumerate(NAMEN):
        x, y = i % SPALTEN * B, i // SPALTEN * H
        datei = os.path.join(ziel, f'sticker_{name}.webp')
        blatt.crop((x, y, x + B, y + H)).save(datei, 'WEBP', quality=88, method=6)
        summe += os.path.getsize(datei)
    print(len(NAMEN), 'Sticker,', summe // 1024, 'KB')


if __name__ == '__main__':
    main()
