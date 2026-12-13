'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { transform } = require('../configure-gtnh-privileges.cjs');
const input = [
  '// header',
  '[player]',
  'default_player_rank: true',
  'serverutilities.homes.max: 3',
  'serverutilities.tpa.cooldown: 30s',
  '[uranium]',
  'cointcore.command.charge: true',
  'cointcore.bonus_chunks: 40',
  '[plutonium]',
  'serverutilities.tpa.cooldown: 0s',
  'cointcore.command.heal: true',
  '[quantum]',
  'command.serverutilities.god: true',
  'command.serverutilities.tpl: true',
  'cointcore.fly.other: false',
  'cointcore.bonus_chunks: 100',
  'cointcore.bonus_forceload_chunks: 50',
  '[fusion]',
  'command.serverutilities.tpl: true',
  '[singularity]',
  'command.serverutilities.vanish: true',
  '[moderator]',
  'command.serverutilities.vanish.fakequit: true',
  '// keep this comment',
  '',
].join('\n');

function readSections(text) {
  const sections = new Map();
  let current;
  for (const line of text.split('\n')) {
    const header = /^\[([^\]]+)\]$/.exec(line);
    if (header) {
      current = new Map();
      sections.set(header[1], current);
    } else {
      const property = /^([^:]+):\s*(.*)$/.exec(line);
      if (current && property) current.set(property[1], property[2]);
    }
  }
  return sections;
}

function effectiveValue(sections, rank, key) {
  const section = sections.get(rank);
  if (!section) return undefined;
  const own = section.get(key);
  if (own !== undefined) return own;
  for (const parent of (section.get('parent') || '').split(',').map(p => p.trim()).filter(Boolean)) {
    const inherited = effectiveValue(sections, parent, key);
    if (inherited !== undefined) return inherited;
  }
  return undefined;
}

const first = transform(input);
assert.equal(first.expaddConfigured, false);
assert.equal(transform(first.text).text, first.text, 'repeat must be idempotent');
assert.match(first.text, /\[moderator\]\ncommand.serverutilities.vanish.fakequit: true\n\/\/ keep this comment/);
const sections = readSections(first.text);
const value = (rank, key) => effectiveValue(sections, rank, key);
const tiers = ['thorium', 'uranium', 'plutonium', 'quantum', 'fusion', 'singularity'];
const unlock = {
  'cointcore.command.feed': 0,
  'cointcore.command.heal': 0,
  'cointcore.command.repair': 1,
  'cointcore.keepinventory': 2,
  'cointcore.command.charge': 2,
  'command.serverutilities.fly': 3,
  'command.serverutilities.god': 4,
  'cointcore.command.maxcharge': 4,
  'cointcore.cosmetic.chat_color': 4,
  'command.serverutilities.tpl': 5,
  'command.serverutilities.vanish.toggle': 5,
  'cointcore.command.dset': 5,
  'cointcore.cosmetic.prefix': 5,
  'cointcore.cosmetic.name_color': 5,
  'cointcore.cosmetic.prefix_color': 5,
};
tiers.forEach((rank, index) => {
  assert.equal(value(rank, 'cointcore.bonus_homes'), String(index + 1));
  assert.equal(value(rank, 'cointcore.bonus_chunks'), String([25, 25, 50, 100, 150, 300][index]));
  assert.equal(value(rank, 'cointcore.bonus_forceload_chunks'), String([0, 10, 25, 50, 75, 150][index]));
  assert.equal(value(rank, 'command.serverutilities.vanish'), undefined);
  assert.equal(value(rank, 'command.serverutilities.vanish.fakequit'), undefined);
  assert.equal(value(rank, 'cointcore.command.expadd'), undefined);
  for (const [permission, minimum] of Object.entries(unlock)) {
    assert.equal(value(rank, permission), index >= minimum ? 'true' : undefined, `${rank} ${permission}`);
  }
});
assert.equal(sections.get('thorium').get('parent'), undefined);
assert.equal(value('player', 'serverutilities.homes.max'), '3');
assert.equal(value('player', 'serverutilities.tpa.cooldown'), '30s');
assert.equal(value('uranium', 'cointcore.heal.cooldown'), '5m');
assert.equal(value('uranium', 'cointcore.repair.cooldown'), '5m');
assert.equal(value('plutonium', 'serverutilities.tpa.cooldown'), undefined);
assert.equal(value('plutonium', 'cointcore.charge.cooldown'), '30s');
assert.equal(value('quantum', 'serverutilities.tpa.cooldown'), '0s');
assert.equal(value('singularity', 'cointcore.charge.cooldown'), '0s');
assert.match(transform(first.text, 30).text, /cointcore.expadd.max_levels: 30/);
assert.throws(() => transform(input, 0));
assert.throws(() => transform(input + '[uranium]\n'));
assert.throws(() => transform('[uranium]\n'));
assert.match(transform(input + '[custom.other]\ncointcore.bonus_homes: 42\n').text,
  /\[custom.other\]\ncointcore.bonus_homes: 42/);
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'coint-ranks-'));
const file = path.join(dir, 'ranks.txt');
fs.writeFileSync(file, input);
const command = path.resolve(__dirname, '../configure-gtnh-privileges.cjs');
execFileSync(process.execPath, [command, '--rank-file', file]);
assert.equal(fs.readFileSync(file, 'utf8'), input, 'dry run must not edit');
execFileSync(process.execPath, [command, '--rank-file', file, '--apply']);
const backups = fs.readdirSync(dir).filter(n => n.includes('.before-'));
assert.equal(backups.length, 1);
assert.equal(fs.readFileSync(path.join(dir, backups[0]), 'utf8'), input);
execFileSync(process.execPath, [command, '--rank-file', file, '--apply']);
assert.equal(fs.readdirSync(dir).filter(n => n.includes('.before-')).length, 1);
console.log('PASS: privilege ladder, preserved staff rules, deferred XP quota, idempotence, dry run and exact backup');
