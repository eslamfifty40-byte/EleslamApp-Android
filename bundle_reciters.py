import json, urllib.request
req=urllib.request.Request('https://mp3quran.net/api/v3/reciters?language=ar',headers={'User-Agent':'Mozilla/5.0'})
d=json.load(urllib.request.urlopen(req,timeout=60))
out={'reciters':[{'id':r['id'],'name':r['name'],'moshaf':[{'id':m['id'],'name':m['name'],'server':m['server'],'surah_list':m['surah_list']} for m in r.get('moshaf',[])]} for r in d['reciters']]}
json.dump(out,open('app/src/main/assets/reciters.json','w'),ensure_ascii=False)
print('reciters bundled:',len(out['reciters']))
