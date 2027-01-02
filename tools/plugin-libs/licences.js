// The licences of every package that went into the bundles.
const fs = require('fs'), path = require('path')
const [work, out] = process.argv.slice(2)
const found = new Set()
for (const name of ['buffer', 'cheerio', 'webdav'])
  for (const file of Object.keys(JSON.parse(fs.readFileSync(path.join(work, name + '.meta.json'))).inputs)) {
    const at = file.lastIndexOf('node_modules/')
    if (at < 0) continue
    const parts = file.slice(at + 13).split('/')
    found.add(file.slice(0, at + 13) + parts.slice(0, parts[0].startsWith('@') ? 2 : 1).join('/'))
  }
const text = [...found].sort().map(dir => {
  const info = JSON.parse(fs.readFileSync(path.join(work, dir, 'package.json')))
  const file = fs.readdirSync(path.join(work, dir)).find(f => /^(licen[cs]e|copying)/i.test(f))
  const author = typeof info.author === 'string' ? info.author : info.author?.name
  if (!file) console.error('no licence file: ' + info.name + ' (' + info.license + ')')
  return `${info.name} ${info.version} (${info.license})\n\n` +
    (file ? fs.readFileSync(path.join(work, dir, file), 'utf8').trim() : `Licence: ${info.license}. Author: ${author || 'see the package'}.`)
})
fs.writeFileSync(out, text.join('\n\n' + '-'.repeat(72) + '\n\n').replace(/\r/g, '') + '\n')
console.log(text.length + ' packages')
