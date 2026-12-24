const fixtures = require('./workshop-fixtures.json');
module.exports = async function previewFixture(page, name) {
  const tool = fixtures[name];
  if (!tool) throw new Error('Unknown test fixture: ' + name);
  await page.evaluate(definition => {
    document.getElementById('ws-json').value = JSON.stringify(definition);
    document.getElementById('ws-check').click();
  }, tool);
};
