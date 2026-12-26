#!/usr/bin/env python3
"""生成 app/src/main/assets/poem-verse.tsv（联想用诗句表）。数据：chinese-poetry (MIT)。"""
import json,re,glob,sys,os,subprocess
repo=os.path.join(os.path.dirname(os.path.abspath(__file__)),'..','app','src','main','assets','')
if len(sys.argv)>1:
    cp=sys.argv[1]
else:
    cp=os.path.expanduser('~/chinese-poetry')
    if not os.path.isdir(os.path.join(cp,'全唐诗')):
        subprocess.run(['rm','-rf',cp],check=True)
        subprocess.run(['git','clone','--depth','1','--filter=blob:none','--sparse','https://github.com/chinese-poetry/chinese-poetry',cp],check=True)
        subprocess.run(['git','-C',cp,'sparse-checkout','set','全唐诗','蒙学'],check=True)
tab={}
for l in open(repo+'engine-data/rime/opencc/TSCharacters.txt',encoding='utf-8'):
    p=l.split()
    if len(p)>1 and len(p[0])==1: tab[ord(p[0])]=p[1]
def paras(o,author=''):
    if isinstance(o,dict):
        author=o.get('author',author)
        if isinstance(o.get('paragraphs'),list): yield author,o['paragraphs']
        for k,v in o.items():
            if k!='paragraphs': yield from paras(v,author)
    elif isinstance(o,list):
        for v in o: yield from paras(v,author)
load=lambda f:list(paras(json.load(open(f,encoding='utf-8'))))
major=set('陆游 苏轼 王安石 杨万里 范成大 黄庭坚 欧阳修 朱熹 文天祥 辛弃疾 李清照 范仲淹 梅尧臣 杜甫 白居易 李白 王维 李商隐 杜牧 刘禹锡 韩愈 柳宗元 孟浩然 王昌龄 岑参 高适 李贺 元稹 韦应物'.split())
poems=[]
for f in ['qianjiashi','guwenguanzhi','zengguangxianwen']:
    poems+=load(cp+'/蒙学/%s.json'%f)
for f in sorted(glob.glob(cp+'/全唐诗/poet.*.json')):
    poems+=[x for x in load(f) if x[0].translate(tab) in major]
nxt={}
for a,p in poems:
    ls=[x for x in re.split(r'[^\u3400-\u9fff]+',''.join(x for x in p if isinstance(x,str)).translate(tab)) if x]
    for x,y in zip(ls,ls[1:]+['']):
        if 4<=len(x)<=16: 
            if x not in nxt or not nxt[x]: nxt[x]=y
rows=sorted((k+'\t'+v+'\n').encode() for k,v in nxt.items())
open(repo+'poem-verse.tsv','wb').write(b''.join(rows))
print(len(poems),len(rows),sum(map(len,rows)),[(k,nxt.get(k)) for k in ['位卑未敢忘忧国','山重水复疑无路','不识庐山真面目']])
