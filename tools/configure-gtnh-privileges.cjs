#!/usr/bin/env node
'use strict';

// Edit only the reviewed donor policy. Epoch/staff/player sections are preserved.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const tiers = ['thorium', 'uranium', 'plutonium', 'quantum', 'fusion', 'singularity'];
const grants = {
  thorium: ['cointcore.command.feed', 'cointcore.command.heal'],
  uranium: ['cointcore.command.repair'],
  plutonium: ['cointcore.keepinventory', 'cointcore.command.charge'],
  quantum: ['command.serverutilities.fly'],
  fusion: ['command.serverutilities.god', 'cointcore.command.maxcharge', 'cointcore.cosmetic.chat_color'],
  singularity: [
    'cointcore.command.dset', 'command.serverutilities.tpl', 'command.serverutilities.vanish.toggle',
    'cointcore.cosmetic.prefix', 'cointcore.cosmetic.name_color', 'cointcore.cosmetic.prefix_color',
  ],
};
const chunkBonuses = {
  thorium: [25, 0],
  uranium: [null, 10],
  plutonium: [50, 25],
  fusion: [150, 75],
  singularity: [300, 150],
};
const staffVanishCommands = ['fakejoin', 'fakequit', 'damage_other', 'send_connection_msg'];
const utilityCooldowns = ['tpa', 'spawn', 'rtp', 'homes', 'back', 'warps']
  .map(name => `serverutilities.${name}.cooldown`);
const cointCooldowns = ['feed', 'heal', 'repair', 'charge', 'maxcharge']
  .map(name => `cointcore.${name}.cooldown`);
const specificCooldowns = {
  thorium: { 'cointcore.feed.cooldown': '5m', 'cointcore.heal.cooldown': '5m' },
  uranium: { 'cointcore.repair.cooldown': '5m' },
  plutonium: {
    'cointcore.feed.cooldown': '0s', 'cointcore.heal.cooldown': '0s',
    'cointcore.repair.cooldown': '0s', 'cointcore.charge.cooldown': '30s',
  },
};

function transform(source, expaddMax) {
  const newline = source.includes('\r\n') ? '\r\n' : '\n';
  const lines = source.replace(/^\uFEFF/, '').split(/\r?\n/);
  const sections = new Map();
  let current = null;
  for (const line of lines) {
    const match = /^\s*\[([^\]\r\n]+)\]\s*$/.exec(line);
    if (match) {
      const id = match[1].toLowerCase();
      if (sections.has(id)) throw new Error(`Duplicate rank section: ${id}`);
      current = { id, lines: [line] };
      sections.set(id, current);
    } else if (current) current.lines.push(line);
  }
  for (const id of ['player', 'uranium', 'plutonium', 'quantum', 'fusion'])
    if (!sections.has(id)) throw new Error(`Expected GTNH rank missing: ${id}`);
  if (expaddMax !== undefined && (!Number.isInteger(expaddMax) || expaddMax < 1 || expaddMax > 10000))
    throw new Error('--expadd-max must be an integer from 1 to 10000');

  const changes = [];
  const replacements = new Map();
  for (let i = 0; i < tiers.length; i++) {
    const id = tiers[i];
    const section = sections.get(id) || { id, lines: [`[${id}]`] };
    const props = new Map();
    section.lines.forEach((line, index) => {
      const match = /^\s*([a-zA-Z0-9_.-]+)\s*:\s*(.*?)\s*$/.exec(line);
      if (!match) return;
      if (props.has(match[1])) throw new Error(`Duplicate property in ${id}: ${match[1]}`);
      props.set(match[1], { index, value: match[2] });
    });
    const set = (key, value) => {
      value = String(value);
      const old = props.get(key);
      if (old && old.value === value) return;
      changes.push(`${id}: ${key}: ${old ? old.value : '(absent)'} -> ${value}`);
      if (old) section.lines[old.index] = `${key}: ${value}`;
      else {
        while (section.lines.length && section.lines[section.lines.length - 1] === '') section.lines.pop();
        props.set(key, { index: section.lines.length, value });
        section.lines.push(`${key}: ${value}`);
      }
    };
    const clear = key => {
      const old = props.get(key);
      if (!old) return;
      changes.push(`${id}: ${key}: ${old.value} -> (inherited or default)`);
      section.lines[old.index] = null;
      props.delete(key);
    };
    // Preserve explicit unrelated parents, but give the donor ladder a single unambiguous parent.
    const parents = (props.get('parent')?.value || '').split(',').map(s => s.trim()).filter(Boolean)
      .filter(p => !tiers.includes(p.toLowerCase()) && p.toLowerCase() !== 'player');
    // SU adds its default player rank separately. Inheriting it here would mask epoch limits/format.
    if (i > 0) parents.push(tiers[i - 1]);
    if (parents.length) set('parent', [...new Set(parents)].join(', '));
    else clear('parent');
    set('priority', 19 + i);
    set('power', 19 + i);
    set('cointcore.bonus_homes', i + 1);
    if (i === 0 && !props.has('serverutilities.chat.donor_prefix')) set('serverutilities.chat.donor_prefix', '§7[Thorium]');
    if (i === 5 && !props.has('serverutilities.chat.donor_prefix')) set('serverutilities.chat.donor_prefix', '§5[Singularity]');

    for (const [unlockRank, permissions] of Object.entries(grants)) {
      for (const key of permissions) {
        if (unlockRank === id) set(key, true);
        else clear(key);
      }
    }
    // SU falls back to enclosing permission nodes. A grant on /vanish would include staff subcommands.
    clear('command.serverutilities.vanish');
    for (const subcommand of staffVanishCommands) clear(`command.serverutilities.vanish.${subcommand}`);

    if (chunkBonuses[id]) {
      const [claims, forceLoad] = chunkBonuses[id];
      if (claims === null) clear('cointcore.bonus_chunks');
      else set('cointcore.bonus_chunks', claims);
      set('cointcore.bonus_forceload_chunks', forceLoad);
    }

    for (const key of utilityCooldowns) {
      if (id === 'quantum') set(key, '0s');
      else if (i > tiers.indexOf('quantum') || props.get(key)?.value === '0s') clear(key);
    }
    for (const key of cointCooldowns) {
      const value = id === 'quantum' ? '0s' : specificCooldowns[id]?.[key];
      if (value !== undefined) set(key, value);
      else clear(key);
    }

    if (id === 'singularity' && expaddMax !== undefined) {
      set('cointcore.command.expadd', true);
      set('cointcore.expadd.max_levels', expaddMax);
    }
    replacements.set(id, section.lines.filter(line => line !== null));
  }
  const result = [];
  current = null;
  for (const line of lines) {
    const match = /^\s*\[([^\]\r\n]+)\]\s*$/.exec(line);
    if (match) {
      current = match[1].toLowerCase();
      if (replacements.has(current)) result.push(...replacements.get(current));
    }
    if (!replacements.has(current)) result.push(line);
  }
  for (const id of tiers) if (!sections.has(id)) result.push('', ...replacements.get(id));
  const text = result.join(newline).replace(/(?:\r?\n)*$/, newline);
  return { text, changes, expaddConfigured: expaddMax !== undefined || Boolean(sections.get('singularity')?.lines.some(l => /^\s*cointcore\.expadd\.max_levels\s*:/.test(l))) };
}

function main(argv) {
  const options = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--apply') options.apply = true;
    else if (arg === '--rank-file' || arg === '--expadd-max') {
      if (!argv[i + 1] || argv[i + 1].startsWith('--')) throw new Error(`Missing value for ${arg}`);
      options[arg.slice(2)] = argv[++i];
    } else throw new Error(`Unknown argument: ${arg}`);
  }
  if (!options['rank-file']) throw new Error('Usage: node configure-gtnh-privileges.cjs --rank-file /path/to/ranks.txt [--expadd-max N] [--apply]');
  const file = fs.realpathSync(options['rank-file']);
  const original = fs.readFileSync(file);
  const decoded = new TextDecoder('utf-8', { fatal: true }).decode(original);
  const result = transform(decoded, options['expadd-max'] === undefined ? undefined : Number(options['expadd-max']));
  console.log(result.changes.join('\n') || 'No policy changes required.');
  if (!result.expaddConfigured) console.log('EXPADD: quota left unchanged; non-OP access stays disabled until max_levels is configured.');
  if (!options.apply) { console.log('DRY RUN. No files changed. Add --apply to save with a backup.'); return; }
  if (Buffer.from(result.text).equals(original)) { console.log('UNCHANGED.'); return; }
  if (!fs.readFileSync(file).equals(original)) throw new Error('Ranks changed while preparing the patch; retry');
  const stat = fs.statSync(file);
  const backup = `${file}.before-privileges-${Date.now()}-${crypto.randomBytes(4).toString('hex')}`;
  fs.copyFileSync(file, backup, fs.constants.COPYFILE_EXCL);
  const temp = path.join(path.dirname(file), `.ranks-${crypto.randomUUID()}.tmp`);
  try {
    fs.writeFileSync(temp, result.text, { flag: 'wx', mode: stat.mode & 0o777 });
    if (process.platform !== 'win32') fs.chownSync(temp, stat.uid, stat.gid);
    fs.renameSync(temp, file);
  } finally { if (fs.existsSync(temp)) fs.unlinkSync(temp); }
  console.log(`BACKUP: ${backup}`);
  console.log('SAVED. Run /reload serverutilities:ranks on Alpha, then check replication and non-OP permissions before rollout.');
}

module.exports = { transform };
if (require.main === module) {
  try { main(process.argv.slice(2)); }
  catch (error) { console.error(`STOP: ${error.message}`); process.exitCode = 1; }
}
