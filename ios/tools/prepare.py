"""Assemble iOS and Safari resources from the Android workshop and artwork."""
import hashlib
import json
import shutil
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

ios = Path(__file__).resolve().parents[1]
root = ios.parent
dest = Path(sys.argv[1]).resolve()
if dest == ios / 'Web' or dest == root or dest in root.parents:
    raise SystemExit('Choose a separate output directory.')
shutil.copytree(ios / 'Web', dest, dirs_exist_ok=True)
shutil.copytree(root / 'src/main/assets/agent', dest / 'agent', dirs_exist_ok=True)
adapter = dest / 'agent/native-agent.js'
adapter.write_text(adapter.read_text().replace('Android', 'iOS'))
workshop = dest / 'agent/workshop.js'
js = workshop.read_text()
start = js.index("    'The page supports normal WebView")
end = js.index("    'For a widget embedded", start)
js = js[:start] + "    'Feature pages on iOS run isolated from the host, without native APIs. Each page has private localStorage for up to 100,000 characters and 512 keys. Plugin and program blocks also retain state. Use options for native forecast changes.',\n" + js[end:]
js = js.replace('Android could not apply these interface changes.', 'Could not apply these interface changes.')
workshop.write_text('\n'.join(line.rstrip() for line in js.split('\n')))
xml = ET.parse(root / 'src/main/res/drawable/mountain_horizon.xml').getroot()
a = '{http://schemas.android.com/apk/res/android}'
svg = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 128">']
for p in xml:
    svg.append('<path d="%s" fill="%s" fill-opacity="%s" stroke="%s" stroke-opacity="%s" stroke-width="%s" stroke-linecap="round" stroke-linejoin="round"/>' % (
        p.get(a+'pathData'), '#ff8588' if p.get(a+'fillColor') else 'none', p.get(a+'fillAlpha','1'),
        '#ff8588' if p.get(a+'strokeColor') else 'none', p.get(a+'strokeAlpha','1'), p.get(a+'strokeWidth','1')))
(dest/'mountains.svg').write_text(''.join(svg)+'</svg>')
for name in ['agent/start.js','agent/index.html']:
    (dest/name).unlink(missing_ok=True)
files = sorted(p for p in dest.rglob('*') if p.is_file() and p.name != 'sw.js')
digest = hashlib.sha256(b''.join(p.read_bytes() for p in files)).hexdigest()[:16]
assets = ['./'] + ['./'+str(p.relative_to(dest)) for p in files]
(dest/'sw.js').write_text("""
const cacheName='yhwh-weather-%s', files=%s;
self.addEventListener('install', e=>e.waitUntil(caches.open(cacheName).then(c=>c.addAll(files)).then(()=>self.skipWaiting())));
self.addEventListener('activate', e=>e.waitUntil(caches.keys().then(keys=>Promise.all(keys.filter(k=>k.startsWith('yhwh-weather-') && k!==cacheName).map(k=>caches.delete(k)))).then(()=>self.clients.claim())));
self.addEventListener('fetch', e=>{
  const url=new URL(e.request.url);
  if(e.request.method!=='GET'||!url.href.startsWith(self.registration.scope))return;
  e.respondWith(caches.open(cacheName).then(async c=>(await c.match(e.request))||fetch(e.request)));
});
""" % (digest,json.dumps(assets)))
