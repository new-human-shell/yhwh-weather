const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const http = require('node:http');
const path = require('node:path');
const { chromium } = require('playwright-core');

const resources = path.resolve(__dirname, '../Forecast');
const types = {'.html':'text/html', '.js':'text/javascript', '.css':'text/css',
  '.png':'image/png', '.svg':'image/svg+xml', '.webmanifest':'application/manifest+json'};

async function main() {
  const server = http.createServer(async (req, res) => {
    const name = new URL(req.url, 'http://localhost').pathname.replace(/\/$/, '/index.html');
    try {
      const bytes = await fs.readFile(path.join(resources, name));
      res.writeHead(200, {'Content-Type':types[path.extname(name)]});
      res.end(bytes);
    } catch { res.writeHead(404); res.end(); }
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH});
  try {
    const page = await browser.newPage({viewport:{width:393, height:852}});
    const errors = [];
    page.on('pageerror', error => { errors.push(error.message); console.error('Page error', error.message); });
    page.on('console', entry => { if (entry.type() === 'error') console.error('Browser error', entry.text()); });
    await page.addInitScript(() => {
      // Some embedded browsers append a POSIX variant to a valid language tag.
      Object.defineProperty(navigator, 'language', {value:'en-US@posix'});
      window.Plan = {command(type, raw) {
        const detail = {type, selected:0, accounts:[{connected:true, signedIn:true}],
          textModels:[{slug:'fixture', display:'Fixture model'}]};
        if (type === 'extend') {
          window.fixtureRequest = JSON.parse(raw);
          detail.result = JSON.stringify({title:'Weather heading', place:'home', blocks:[],
            options:{title:'Local sky'}});
        }
        setTimeout(() => window.dispatchEvent(new CustomEvent('plan-result', {detail})), 5);
      }};
    });
    await page.goto('http://127.0.0.1:' + server.address().port);
    await page.getByRole('button', {name:/Agent connected/}).click();
    await page.locator('#ws-ask').fill('Change my title to Local sky');
    await page.locator('#ws-apply-chat').click();
    await page.waitForFunction(() => document.querySelector('#forecast h1').textContent === 'Local sky');
    const input = await page.evaluate(() => JSON.parse(window.fixtureRequest.input));
    assert.deepEqual(input, {request:'Change my title to Local sky', revise:null});
    await page.reload();
    await page.getByRole('heading', {name:'Local sky', exact:true}).waitFor();

    async function openPage(html) {
      await page.evaluate(html => window.NativeCapabilities.request('test', JSON.stringify({
        op:'page', featureId:'test-counter', title:'Counter', html
      })), html);
      return page.frameLocator('#feature iframe');
    }
    const counter = await openPage('<button onclick="localStorage.setItem(\'count\',1);this.textContent=1">0</button>');
    await counter.getByRole('button', {name:'0'}).click();
    await counter.getByRole('button', {name:'1'}).waitFor();
    const frame = page.frames().find(frame => frame.parentFrame());
    assert.equal(await frame.evaluate(() => {
      try { return !!window.parent.Plan; } catch { return false; }
    }), false);
    await page.getByRole('button', {name:'Done', exact:true}).click();
    await page.reload();
    const restored = await openPage('<p></p><script>document.querySelector("p").textContent="Saved "+localStorage.getItem("count")</script>');
    await restored.getByText('Saved 1').waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
    server.close();
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
