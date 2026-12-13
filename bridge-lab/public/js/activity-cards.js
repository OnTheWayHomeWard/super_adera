// Activity cards: the rules of the contract (docs/src/17-activities.html, sections 8, 9 and 14), shared by the Bridge Lab
// backend (feed, answers) and the composer page (live checks while editing).
//   validateCard(card, lim, now)   what the super app's card checker must refuse, with the reason it reports
//   checkFeed(cards, lim, now)     what the super app should show from a feed answer (valid ones, first maxCards)
//   resolveCard(activity, alias)   the card one alias gets (audience: all, a list, per-user variants)
//   validateAnswer(card, answer)   is this answer one of the things THIS card offered?
//   answeredText(card, answer)     the "You answered ..." line returned with the answered card
// Browser: window.ActivityCards. Node: module.exports.
(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.ActivityCards = api;
})(typeof self !== "undefined" ? self : this, function () {
  "use strict";

  const TYPES = ["info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status"];
  const OPTION_RANGE = { yes_no: [2, 2], choice: [2, 6], dropdown: [2, 20], multi_choice: [2, 10] };
  const ID_RE = /^[A-Za-z0-9_.:-]{1,64}$/;
  const LANGS = ["en", "am", "om"];
  const DEFAULT_LIM = { types: TYPES.slice(), maxCards: 5, maxHours: 24, maxCardBytes: 4096 };
  // the drop reasons the phone reports (POST /api/v1/activity-drops), plus "expired" (hidden, not reported)
  const REASONS = ["type_not_allowed", "expiry_too_long", "too_large", "over_max_cards", "invalid_card", "expired"];

  const isObj = (v) => v !== null && typeof v === "object" && !Array.isArray(v);
  const bytes = (v) => (typeof TextEncoder !== "undefined" ? new TextEncoder().encode(JSON.stringify(v)).length : Buffer.byteLength(JSON.stringify(v)));
  const chars = (s) => [...s].length; // code points, so Amharic letters count as one each

  // a text: a plain string, or a map of languages (en, am, om) with at least one non-empty value; each at most `max` characters
  function textProblem(v, max) {
    if (typeof v === "string") return !v.trim() ? "is empty" : chars(v) > max ? "is longer than " + max + " characters" : null;
    if (!isObj(v)) return "must be a text or a map {en, am, om}";
    const keys = Object.keys(v);
    if (!keys.length) return "has no language";
    for (const k of keys) {
      if (!LANGS.includes(k)) return "has an unknown language " + JSON.stringify(k) + " (en, am, om)";
      if (typeof v[k] !== "string" || !v[k].trim()) return "." + k + " is empty or not a text";
      if (chars(v[k]) > max) return "." + k + " is longer than " + max + " characters";
    }
    return null;
  }

  function pick(text, lang) {
    if (typeof text === "string") return text;
    if (!isObj(text)) return "";
    return text[lang] || text.en || text[Object.keys(text)[0]] || "";
  }

  /**
   * The super app's card checker. Returns a list of problems, each {reason, field, message};
   * an empty list means the card may be shown. The first problem's reason is what the super app reports as dropped.
   * @param card the card as served by the feed
   * @param lim  {types, maxHours, maxCardBytes} from the ticket (lim claim)
   * @param now  milliseconds (Date.now())
   */
  function validateCard(card, lim, now) {
    lim = Object.assign({}, DEFAULT_LIM, lim || {});
    now = now == null ? Date.now() : now;
    const out = [];
    const bad = (reason, field, message) => out.push({ reason, field, message });
    if (!isObj(card)) return [{ reason: "invalid_card", field: "card", message: "a card must be a JSON object" }];
    const size = bytes(card);
    if (size > lim.maxCardBytes) bad("too_large", "card", "the card is " + size + " bytes of JSON, more than maxCardBytes " + lim.maxCardBytes);
    if (!TYPES.includes(card.type)) bad("type_not_allowed", "type", "type " + JSON.stringify(card.type) + " is not one of the phase-1 types");
    else if (!(lim.types || []).includes(card.type)) bad("type_not_allowed", "type", "type " + card.type + " is not approved for this app (" + (lim.types || []).join(", ") + ")");
    if (typeof card.id !== "string" || !ID_RE.test(card.id)) bad("invalid_card", "id", "id must be 1 to 64 of A-Z a-z 0-9 _ . : -");
    if (card.version !== undefined && !(Number.isInteger(card.version) && card.version >= 0)) bad("invalid_card", "version", "version must be a whole number");
    const tp = textProblem(card.title, 80);
    if (tp) bad("invalid_card", "title", "title " + tp);
    if (card.body !== undefined && card.body !== null) {
      const bp = textProblem(card.body, 500);
      if (bp) bad("invalid_card", "body", "body " + bp);
    }
    if (card.image !== undefined && card.image !== null) {
      let ok = false;
      try { ok = typeof card.image === "string" && new URL(card.image).protocol === "https:" && card.image.length <= 2000; } catch { ok = false; }
      if (!ok) bad("invalid_card", "image", "image must be an https URL");
    }
    const exp = typeof card.expiresAt === "string" ? Date.parse(card.expiresAt) : NaN;
    if (Number.isNaN(exp)) bad("invalid_card", "expiresAt", "expiresAt is required (an ISO time)");
    else if (exp <= now) bad("expired", "expiresAt", "expiresAt has passed (" + card.expiresAt + "): the card is hidden (not reported as dropped)");
    else if (exp > now + lim.maxHours * 3600000) bad("expiry_too_long", "expiresAt", "expiresAt is " + Math.round((exp - now) / 360000) / 10 + " h away, more than maxHours " + lim.maxHours);
    if (card.answer !== undefined && card.answer !== null && !isObj(card.answer)) bad("invalid_card", "answer", "answer must be null or an object");
    if (card.answeredText !== undefined && card.answeredText !== null) {
      const ap = textProblem(card.answeredText, 200);
      if (ap) bad("invalid_card", "answeredText", "answeredText " + ap);
    }
    if (card.button !== undefined && card.button !== null) {
      if (!["info", "status"].includes(card.type)) bad("invalid_card", "button", "only info and status cards have a button");
      else if (!isObj(card.button)) bad("invalid_card", "button", "button must be {label, path}");
      else {
        const lp = textProblem(card.button.label, 30);
        if (lp) bad("invalid_card", "button.label", "button.label " + lp);
        if (typeof card.button.path !== "string" || !/^\/(?!\/)/.test(card.button.path) || card.button.path.length > 500) bad("invalid_card", "button.path", "button.path must start with one \"/\" (it opens the mini app at that path, never another site)");
      }
    }
    // per type
    const range = OPTION_RANGE[card.type];
    if (range) {
      if (!Array.isArray(card.options)) bad("invalid_card", "options", "options must be a list");
      else {
        if (card.options.length < range[0] || card.options.length > range[1]) bad("invalid_card", "options", card.type + " needs " + (range[0] === range[1] ? range[0] : range[0] + " to " + range[1]) + " options, has " + card.options.length);
        const seen = new Set();
        card.options.forEach((o, i) => {
          if (!isObj(o) || typeof o.value !== "string" || !ID_RE.test(o.value)) bad("invalid_card", "options[" + i + "].value", "option value must be 1 to 64 of A-Z a-z 0-9 _ . : -");
          else if (seen.has(o.value)) bad("invalid_card", "options[" + i + "].value", "option value " + o.value + " is used twice");
          else seen.add(o.value);
          if (isObj(o)) { const lp = textProblem(o.label, 60); if (lp) bad("invalid_card", "options[" + i + "].label", "option label " + lp); }
        });
      }
    }
    if (card.type === "dropdown") {
      for (const f of ["placeholder", "submitLabel"]) if (card[f] !== undefined && card[f] !== null) { const p = textProblem(card[f], 60); if (p) bad("invalid_card", f, f + " " + p); }
    }
    if (card.type === "multi_choice" && Array.isArray(card.options)) {
      const n = card.options.length;
      const min = card.min === undefined ? 1 : card.min;
      const max = card.max === undefined ? n : card.max;
      if (!Number.isInteger(min) || min < 1) bad("invalid_card", "min", "min must be a whole number of at least 1");
      if (!Number.isInteger(max) || max > n || max < min) bad("invalid_card", "max", "max must be between min and the number of options (" + n + ")");
    }
    if (card.type === "rating") {
      const stars = card.stars === undefined ? 5 : card.stars;
      if (!Number.isInteger(stars) || stars < 3 || stars > 5) bad("invalid_card", "stars", "stars must be 3, 4 or 5");
      if (card.comment !== undefined && card.comment !== null) {
        if (!isObj(card.comment) || typeof card.comment.enabled !== "boolean") bad("invalid_card", "comment", "comment must be {enabled, placeholder?, maxLength?}");
        else {
          if (card.comment.maxLength !== undefined && !(Number.isInteger(card.comment.maxLength) && card.comment.maxLength >= 1 && card.comment.maxLength <= 500)) bad("invalid_card", "comment.maxLength", "comment.maxLength must be 1 to 500");
          if (card.comment.placeholder !== undefined) { const p = textProblem(card.comment.placeholder, 60); if (p) bad("invalid_card", "comment.placeholder", "comment.placeholder " + p); }
        }
      }
    }
    if (card.type === "text") {
      if (!Number.isInteger(card.maxLength) || card.maxLength < 1 || card.maxLength > 500) bad("invalid_card", "maxLength", "maxLength must be 1 to 500");
      if (card.placeholder !== undefined) { const p = textProblem(card.placeholder, 60); if (p) bad("invalid_card", "placeholder", "placeholder " + p); }
    }
    if (card.type === "status") {
      if (!Array.isArray(card.steps) || card.steps.length < 2 || card.steps.length > 8) bad("invalid_card", "steps", "status needs 2 to 8 steps");
      else {
        card.steps.forEach((s, i) => { const p = isObj(s) ? textProblem(s.label, 60) : "must be {label}"; if (p) bad("invalid_card", "steps[" + i + "]", "step " + p); });
        if (!Number.isInteger(card.current) || card.current < 0 || card.current >= card.steps.length) bad("invalid_card", "current", "current must be a step index from 0 to " + (card.steps.length - 1));
      }
    }
    if ((card.type === "info" || card.type === "status") && card.answer) bad("invalid_card", "answer", card.type + " cards are never answered");
    // the most specific reason first: type, expiry, size, then field problems
    return out.sort((a, b) => REASONS.indexOf(a.reason) - REASONS.indexOf(b.reason));
  }

  /** What the super app should do with one feed answer: drop bad cards (with the reason), show the first maxCards valid ones. */
  function checkFeed(cards, lim, now) {
    lim = Object.assign({}, DEFAULT_LIM, lim || {});
    const shown = [];
    const dropped = [];
    const ids = new Set();
    for (const c of Array.isArray(cards) ? cards : []) {
      const problems = validateCard(c, lim, now);
      if (!problems.length && ids.has(c.id)) problems.push({ reason: "invalid_card", field: "id", message: "id " + c.id + " appears twice in the feed" });
      if (problems.length) { dropped.push({ id: c && c.id, reason: problems[0].reason, problems }); continue; }
      ids.add(c.id);
      if (shown.length >= lim.maxCards) { dropped.push({ id: c.id, reason: "over_max_cards", problems: [{ reason: "over_max_cards", field: "cards", message: "only the first " + lim.maxCards + " valid cards are shown" }] }); continue; }
      shown.push(c);
    }
    return { shown, dropped };
  }

  // ------------------------------------------------------------------------------------------------ audience and variants
  /**
   * The card one alias gets from an activity, or null when it is not for them.
   * activity: { id, version, card: {type, title, ...}, audience: {kind: "all"|"list"|"variants", aliases: [], othersGetBase},
   *             variants: { alias: {title?, body?, options?, ...} }, closedAt }
   * Variants override the base card's fields for that alias (for example each alias gets its own dropdown options).
   */
  function resolveCard(activity, alias) {
    if (!activity || activity.closedAt) return null;
    const aud = activity.audience || { kind: "all" };
    let override = null;
    if (aud.kind === "list") {
      if (!(aud.aliases || []).includes(alias)) return null;
    } else if (aud.kind === "variants") {
      override = (activity.variants || {})[alias] || null;
      if (!override && !aud.othersGetBase) return null;
    }
    const card = Object.assign({ id: activity.id, type: activity.card.type }, activity.card, override || {});
    card.id = activity.id;
    card.type = activity.card.type;
    if (activity.version !== undefined) card.version = activity.version;
    return card;
  }

  // ------------------------------------------------------------------------------------------------ answers
  /** The answer object from a request body: the contract's {"answer": {...}}, or the design page's top-level value/values/stars/text. */
  function answerFromBody(b) {
    if (!isObj(b)) return null;
    if (isObj(b.answer)) return b.answer;
    const a = {};
    for (const k of ["value", "values", "stars", "comment", "text"]) if (b[k] !== undefined) a[k] = b[k];
    return Object.keys(a).length ? a : null;
  }

  /** null when the answer fits what THIS card offered, else the reason (the answer endpoint then says 422 invalid_answer). */
  function validateAnswer(card, answer) {
    if (!isObj(answer)) return "answer must be an object";
    const values = (card.options || []).map((o) => o.value);
    const extra = (allowed) => Object.keys(answer).filter((k) => !allowed.includes(k));
    switch (card.type) {
      case "info":
      case "status":
        return card.type + " cards take no answer";
      case "yes_no":
      case "choice":
      case "dropdown":
        if (extra(["value"]).length) return "unexpected fields " + extra(["value"]).join(", ") + " (want {\"value\"})";
        if (typeof answer.value !== "string") return "value must be a text";
        return values.includes(answer.value) ? null : "value " + JSON.stringify(answer.value) + " was not offered to this user (offered: " + values.join(", ") + ")";
      case "multi_choice": {
        if (extra(["values"]).length) return "unexpected fields " + extra(["values"]).join(", ") + " (want {\"values\": [...]})";
        const v = answer.values;
        if (!Array.isArray(v) || v.some((x) => typeof x !== "string")) return "values must be a list of texts";
        if (new Set(v).size !== v.length) return "a value is chosen twice";
        const notOffered = v.filter((x) => !values.includes(x));
        if (notOffered.length) return "not offered to this user: " + notOffered.join(", ");
        const min = card.min === undefined ? 1 : card.min;
        const max = card.max === undefined ? values.length : card.max;
        return v.length < min || v.length > max ? "choose " + (min === max ? min : min + " to " + max) + ", got " + v.length : null;
      }
      case "rating": {
        if (extra(["stars", "comment"]).length) return "unexpected fields " + extra(["stars", "comment"]).join(", ");
        const stars = card.stars === undefined ? 5 : card.stars;
        if (!Number.isInteger(answer.stars) || answer.stars < 1 || answer.stars > stars) return "stars must be 1 to " + stars;
        if (answer.comment !== undefined && answer.comment !== null && answer.comment !== "") {
          if (!card.comment || !card.comment.enabled) return "this card asks for no comment";
          if (typeof answer.comment !== "string") return "comment must be a text";
          const max = card.comment.maxLength || 500;
          if (chars(answer.comment) > max) return "comment is longer than " + max + " characters";
        }
        return null;
      }
      case "text": {
        if (extra(["text"]).length) return "unexpected fields " + extra(["text"]).join(", ") + " (want {\"text\"})";
        if (typeof answer.text !== "string" || !answer.text.trim()) return "text must be a non-empty text";
        return chars(answer.text) > (card.maxLength || 500) ? "text is longer than " + (card.maxLength || 500) + " characters" : null;
      }
      default:
        return "unknown card type " + card.type;
    }
  }

  /** The "answered" line, in English and Amharic, built from the labels THIS user was offered. */
  function answeredText(card, answer) {
    const label = (value, lang) => pick(((card.options || []).find((o) => o.value === value) || {}).label, lang) || value;
    const make = (lang) => {
      const you = lang === "am" ? "መልስዎ፦ " : "You answered: ";
      switch (card.type) {
        case "yes_no":
        case "choice":
        case "dropdown": return you + label(answer.value, lang) + " ✓";
        case "multi_choice": return you + answer.values.map((v) => label(v, lang)).join(", ") + " ✓";
        case "rating": return (lang === "am" ? "ደረጃዎ፦ " : "You rated: ") + "★".repeat(answer.stars) + "☆".repeat((card.stars || 5) - answer.stars);
        case "text": return lang === "am" ? "መልስዎ ደርሷል ✓" : "Thanks, we got your answer ✓";
        default: return "";
      }
    };
    return { en: make("en"), am: make("am") };
  }

  return { TYPES, OPTION_RANGE, ID_RE, DEFAULT_LIM, REASONS, bytes, textProblem, pick, validateCard, checkFeed, resolveCard, answerFromBody, validateAnswer, answeredText };
});
