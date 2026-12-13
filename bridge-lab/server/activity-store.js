// Activities and answers of Bridge Lab, kept in one JSON file so a restart keeps them (default .local/data/activities.json).
// Writes are atomic (a temporary file in the same folder, fsync, rename) and coalesced: many changes in a burst give one write.
// If the file cannot be written (read-only mount, no folder), everything keeps working in memory and lastError says why.
"use strict";
const fs = require("node:fs");
const path = require("node:path");

const EMPTY = () => ({ version: 1, activities: [], answers: [], aliases: {}, behaviour: {} });

class ActivityStore {
  constructor(file, opts = {}) {
    this.file = file;
    this.delayMs = opts.delayMs ?? 50;
    this.data = EMPTY();
    this.lastError = null;
    this.lastSavedAt = null;
    this.rev = 0; // grows on every change (the composer polls it)
    this.timer = null;
    this.load();
  }

  load() {
    try {
      const raw = JSON.parse(fs.readFileSync(this.file, "utf8"));
      const d = EMPTY();
      for (const k of Object.keys(d)) if (raw && raw[k] !== undefined) d[k] = raw[k];
      if (!Array.isArray(d.activities) || !Array.isArray(d.answers)) throw new Error("activities and answers must be lists");
      this.data = d;
    } catch (e) {
      if (e.code !== "ENOENT") {
        this.lastError = "could not read " + this.file + ": " + e.message;
        console.warn(this.lastError + " (starting empty; the old file is kept as .bad)");
        try { fs.renameSync(this.file, this.file + ".bad"); } catch { /* ignore */ }
      }
      this.data = EMPTY();
    }
    this.reindex();
  }

  reindex() {
    this.byId = new Map(this.data.activities.map((a) => [a.id, a]));
    this.byAnswerId = new Map(this.data.answers.map((x) => [x.answerId, x]));
  }

  // every change goes through here: bump the revision and schedule a write
  changed() {
    this.rev++;
    if (this.timer) return;
    this.timer = setTimeout(() => { this.timer = null; this.saveNow(); }, this.delayMs);
    if (this.timer.unref) this.timer.unref();
  }

  saveNow() {
    if (this.timer) { clearTimeout(this.timer); this.timer = null; }
    const dir = path.dirname(this.file);
    const tmp = path.join(dir, "." + path.basename(this.file) + "." + process.pid + ".tmp");
    try {
      fs.mkdirSync(dir, { recursive: true });
      const fd = fs.openSync(tmp, "w", 0o600);
      try {
        fs.writeSync(fd, JSON.stringify(this.data, null, 1));
        fs.fsyncSync(fd);
      } finally {
        fs.closeSync(fd);
      }
      fs.renameSync(tmp, this.file);
      this.lastError = null;
      this.lastSavedAt = new Date().toISOString();
      return true;
    } catch (e) {
      try { fs.unlinkSync(tmp); } catch { /* ignore */ }
      if (this.lastError !== "cannot write " + this.file + ": " + e.message) console.warn("activities are kept in memory only: cannot write " + this.file + ": " + e.message);
      this.lastError = "cannot write " + this.file + ": " + e.message;
      return false;
    }
  }

  status() {
    return { file: this.file, persisted: !this.lastError, lastError: this.lastError, lastSavedAt: this.lastSavedAt, rev: this.rev };
  }

  // ---- activities
  list() { return this.data.activities; }
  get(id) { return this.byId.get(id) || null; }

  add(activity) {
    if (this.byId.has(activity.id)) throw Object.assign(new Error("an activity with id " + activity.id + " exists"), { status: 409, code: "duplicate_id" });
    this.data.activities.unshift(activity); // newest first: the feed keeps this order
    this.byId.set(activity.id, activity);
    this.changed();
    return activity;
  }

  update(id, fn) {
    const a = this.get(id);
    if (!a) return null;
    fn(a);
    a.updatedAt = new Date().toISOString();
    this.changed();
    return a;
  }

  remove(id) {
    const a = this.get(id);
    if (!a) return false;
    this.data.activities = this.data.activities.filter((x) => x.id !== id);
    this.data.answers = this.data.answers.filter((x) => x.activityId !== id);
    this.reindex();
    this.changed();
    return true;
  }

  // ---- answers: one per alias and activity; answerId is unique (a repeated answerId is the same answer)
  answersFor(activityId) { return this.data.answers.filter((x) => x.activityId === activityId); }
  answerOf(activityId, alias) { return this.data.answers.find((x) => x.activityId === activityId && x.alias === alias) || null; }
  answerById(answerId) { return this.byAnswerId.get(answerId) || null; }

  addAnswer(rec) {
    this.data.answers.push(rec);
    this.byAnswerId.set(rec.answerId, rec);
    this.changed();
    return rec;
  }

  clearAnswers(activityId) {
    const before = this.data.answers.length;
    this.data.answers = this.data.answers.filter((x) => x.activityId !== activityId);
    this.reindex();
    this.changed();
    return before - this.data.answers.length;
  }

  // ---- aliases Bridge Lab has seen (launch tokens, activity tickets), for the composer's audience picker
  seeAlias(alias, via) {
    if (typeof alias !== "string" || !alias) return;
    const now = new Date().toISOString();
    const cur = this.data.aliases[alias];
    if (cur && cur.via === via && Date.parse(cur.lastAt) > Date.now() - 60000) return; // no write for every feed call
    this.data.aliases[alias] = { firstAt: cur ? cur.firstAt : now, lastAt: now, via };
    this.changed();
  }

  aliases() {
    return Object.entries(this.data.aliases).map(([alias, v]) => ({ alias, ...v })).sort((a, b) => (a.lastAt < b.lastAt ? 1 : -1));
  }

  // ---- test behaviour (feed delay, forced answers) set in the composer
  behaviour() { return this.data.behaviour; }
  setBehaviour(patch) {
    this.data.behaviour = { ...this.data.behaviour, ...patch };
    this.changed();
    return this.data.behaviour;
  }
}

module.exports = { ActivityStore };
