// Ready-made activities for the composer and the test catalogue (group AC).
//   SAMPLES   one good card of each of the 8 types, plus per-user variants: the super app must show and answer them
//   BREAKERS  rule-breaking cards: the super app must refuse them (each says how)
// Each preset: { label, expect (what the super app should do), build(now, ctx) -> { card, audience?, variants?, breaker? } }
// ctx: { aliases: [aliases Bridge Lab has seen], count }. Browser: window.ActivityPresets. Node: module.exports.
(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.ActivityPresets = api;
})(typeof self !== "undefined" ? self : this, function () {
  "use strict";

  const hours = (now, h) => new Date(now + h * 3600000).toISOString();
  const opt = (value, en, am) => ({ value, label: am ? { en, am } : { en } });
  const IMG = "https://picsum.photos/seed/adera-activity/800/400";

  const SAMPLES = {
    sample_info: {
      label: "info: an announcement with an image and a button",
      expect: "Shown with title, body and image; no answer; the button opens Bridge Lab at /deeplink/activity.",
      build: (now) => ({ card: { type: "info", title: { en: "Bridge Lab news", am: "የብሪጅ ላብ ዜና" }, body: { en: "This is an info card. Tap the button to open Bridge Lab at /deeplink/activity.", am: "ይህ የመረጃ ካርድ ነው።" },
        image: IMG, button: { label: { en: "Open Bridge Lab", am: "ብሪጅ ላብን ክፈት" }, path: "/deeplink/activity?from=card" }, expiresAt: hours(now, 6) } }),
    },
    sample_yes_no: {
      label: "yes_no: two buttons",
      expect: "Shown with Yes and No; a tap sends {\"value\": \"yes\"|\"no\"}; the card leaves \"Needs you\".",
      build: (now) => ({ card: { type: "yes_no", title: { en: "Coming to the test meetup?", am: "ወደ ሙከራ ስብሰባው ይመጣሉ?" }, body: { en: "Friday 10:00 at the lab." },
        options: [opt("yes", "Yes", "አዎ"), opt("no", "No", "አይ")], expiresAt: hours(now, 6) } }),
    },
    sample_choice: {
      label: "choice: four buttons",
      expect: "Shown with 4 choices; one tap sends {\"value\"}.",
      build: (now) => ({ card: { type: "choice", title: { en: "Which day suits you?", am: "የትኛው ቀን ይመችዎታል?" },
        options: [opt("mon", "Monday", "ሰኞ"), opt("wed", "Wednesday", "ረቡዕ"), opt("fri", "Friday", "ዓርብ"), opt("sat", "Saturday", "ቅዳሜ")], expiresAt: hours(now, 6) } }),
    },
    sample_dropdown: {
      label: "dropdown: 8 options, placeholder, submit label",
      expect: "A list with placeholder and a submit button labelled Book; sends {\"value\"}.",
      build: (now) => ({ card: { type: "dropdown", title: { en: "Pick your pickup time", am: "የመውሰጃ ሰዓት ይምረጡ" }, placeholder: { en: "Choose a time", am: "ሰዓት ይምረጡ" }, submitLabel: { en: "Book", am: "ያዝ" },
        options: ["08", "09", "10", "11", "13", "14", "15", "16"].map((h) => opt("t" + h, h + ":00")), expiresAt: hours(now, 6) } }),
    },
    sample_multi_choice: {
      label: "multi_choice: 5 options, choose 1 to 3",
      expect: "Check boxes; the submit button works only with 1 to 3 chosen; sends {\"values\": [...]}.",
      build: (now) => ({ card: { type: "multi_choice", title: { en: "Which topics interest you?", am: "የትኞቹ ርዕሶች ይስቡዎታል?" }, min: 1, max: 3,
        options: [opt("pay", "Payments", "ክፍያ"), opt("ride", "Rides", "ጉዞ"), opt("food", "Food", "ምግብ"), opt("news", "News", "ዜና"), opt("jobs", "Jobs", "ሥራ")], expiresAt: hours(now, 6) } }),
    },
    sample_rating: {
      label: "rating: 5 stars with a comment",
      expect: "5 stars and a comment box (at most 200 characters); sends {\"stars\", \"comment\"}.",
      build: (now) => ({ card: { type: "rating", title: { en: "How was your last test run?", am: "የመጨረሻው ሙከራ እንዴት ነበር?" }, stars: 5,
        comment: { enabled: true, placeholder: { en: "Tell us more (optional)" }, maxLength: 200 }, expiresAt: hours(now, 6) } }),
    },
    sample_text: {
      label: "text: free text up to 140 characters",
      expect: "A text box with a counter, at most 140 characters; sends {\"text\"}.",
      build: (now) => ({ card: { type: "text", title: { en: "Any wish for Bridge Lab?", am: "ለብሪጅ ላብ ምኞት አለዎት?" }, placeholder: { en: "Type here" }, maxLength: 140, expiresAt: hours(now, 6) } }),
    },
    sample_status: {
      label: "status: 4 steps, at step 1 (move it with Next step)",
      expect: "A progress line with 4 steps, the first done; after Next step (and a refresh) the next one; no answer.",
      build: (now) => ({ card: { type: "status", title: { en: "Your test order", am: "የሙከራ ትዕዛዝዎ" },
        steps: [{ label: { en: "Received", am: "ደርሷል" } }, { label: { en: "Packed", am: "ታሽጓል" } }, { label: { en: "On the way", am: "በመንገድ ላይ" } }, { label: { en: "Delivered", am: "ደርሷል" } }],
        current: 0, button: { label: { en: "Track" }, path: "/deeplink/activity?order=1" }, expiresAt: hours(now, 12) } }),
    },
    sample_expires_soon: {
      label: "yes_no that expires in 3 minutes",
      expect: "Shown now; hidden by the phone itself when the 3 minutes are over, even with no new fetch.",
      build: (now) => ({ card: { type: "yes_no", title: { en: "Short question: gone in 3 minutes" }, options: [opt("yes", "Yes", "አዎ"), opt("no", "No", "አይ")], expiresAt: hours(now, 0.05) } }),
    },
    sample_variants: {
      label: "dropdown with per-user options (each seen user gets their own slots)",
      expect: "Two users see different options; an answer with another user's option is refused (422).",
      build: (now, ctx) => {
        const aliases = (ctx && ctx.aliases) || [];
        const slots = ["08", "09", "10", "11", "13", "14", "15", "16"];
        const variants = {};
        aliases.forEach((a, i) => {
          const mine = Array.from({ length: 2 + (i % 3) }, (_, k) => slots[(i * 2 + k) % slots.length]); // 2, 3 or 4 slots, different per user
          variants[a] = { title: { en: "Your free slots (" + mine.length + ")" }, options: mine.map((h) => opt("s" + h, h + ":00")) };
        });
        return {
          card: { type: "dropdown", title: { en: "Pick one of your free slots" }, submitLabel: { en: "Book" }, options: [opt("s12", "12:00"), opt("s17", "17:00")], expiresAt: hours(now, 6) },
          audience: { kind: "variants", aliases: aliases.slice(), othersGetBase: true }, variants,
        };
      },
    },
  };

  // ---------------------------------------------------------------------------------------------- rule breakers
  // Cards the super app must refuse. Bridge Lab serves them as they are; each says what the super app should do.
  // reason: what the phone reports in POST /api/v1/activity-drops ("expired" and "html" are hidden / plain text, not reported).
  const drop = (reason, extra) => "The super app must **not show** this card and must count it as dropped with reason `" + reason + "` (POST /api/v1/activity-drops)." + (extra ? " " + extra : "");
  const base = (now, title, more) => Object.assign({ type: "info", title: { en: title }, body: { en: "Rule breaker made by Bridge Lab. If you can see this card in the Activity tab, the super app's checker let it through." }, expiresAt: hours(now, 2) }, more || {});
  const limOf = (ctx) => Object.assign({ types: [], maxCards: 5, maxHours: 24, maxCardBytes: 4096 }, (ctx && ctx.lim) || {});
  const pad = (card, size) => { card.padding = ""; const n = size - JSON.stringify(card).length; card.padding = "x".repeat(Math.max(0, n)); return card; };

  const BREAKERS = {
    break_unknown_type: {
      label: "Unapproved type: \"pay\" (not a phase-1 type)", reason: "type_not_allowed", expect: drop("type_not_allowed"),
      build: (now) => ({ card: { type: "pay", title: { en: "Pay 100 ETB now" }, amount: 100, currency: "ETB", expiresAt: hours(now, 2) } }),
    },
    break_unticked_type: {
      label: "Approved type that staff unticked (a rating card)", reason: "type_not_allowed",
      expect: "First untick **rating** for Bridge Lab in the backoffice (App > Activities), then refresh the Activity tab. " + drop("type_not_allowed", "While rating is still ticked the card is fine and must show."),
      build: (now) => ({ card: { type: "rating", title: { en: "Rule breaker: rate us (rating must be unticked first)" }, stars: 5, expiresAt: hours(now, 2) } }),
    },
    break_expiry_too_long: {
      label: "Expiry longer than maxHours (maxHours + 24 h)", reason: "expiry_too_long", expect: drop("expiry_too_long"),
      build: (now, ctx) => ({ card: base(now, "Rule breaker: expires in maxHours + 24 h", { expiresAt: hours(now, limOf(ctx).maxHours + 24) }) }),
    },
    break_expiry_31_days: {
      label: "Expiry in 31 days (longer than any app may have: 720 h)", reason: "expiry_too_long", expect: drop("expiry_too_long"),
      build: (now) => ({ card: base(now, "Rule breaker: expires in 31 days", { expiresAt: hours(now, 31 * 24) }) }),
    },
    break_too_large: {
      label: "Card bigger than 8 KB (more than any app may have)", reason: "too_large", expect: drop("too_large"),
      build: (now) => ({ card: pad(base(now, "Rule breaker: 9 KB card"), 9000) }),
    },
    break_just_over_size: {
      label: "Card just over maxCardBytes (limit + 50 bytes)", reason: "too_large", expect: drop("too_large", "A card of exactly maxCardBytes is fine; this one is 50 bytes more."),
      build: (now, ctx) => ({ card: pad(base(now, "Rule breaker: maxCardBytes + 50"), limOf(ctx).maxCardBytes + 50) }),
    },
    break_too_many: {
      label: "Too many cards (several valid info cards at once)", reason: "over_max_cards",
      expect: "The super app shows **only the first maxCards** valid cards of Bridge Lab's feed (card 1, 2, ... in order) and ignores the rest (reason `over_max_cards`).",
      build: (now, ctx) => {
        const n = Math.min(Math.max(Number(ctx && ctx.count) || limOf(ctx).maxCards + 2, 2), 15);
        const list = [];
        for (let i = n; i >= 1; i--) list.push({ card: base(now, "Card " + i + " of " + n, { body: { en: "One of " + n + " cards: only the first maxCards may show." } }) }); // created last = first in the feed
        return list;
      },
    },
    break_yes_no_three: {
      label: "Invalid fields: yes_no with 3 options", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "yes_no", title: { en: "Rule breaker: yes, no or maybe?" }, options: [opt("yes", "Yes"), opt("no", "No"), opt("maybe", "Maybe")], expiresAt: hours(now, 2) } }),
    },
    break_duplicate_values: {
      label: "Invalid fields: two options with the same value", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "choice", title: { en: "Rule breaker: duplicate values" }, options: [opt("a", "First"), opt("a", "Second"), opt("b", "Third")], expiresAt: hours(now, 2) } }),
    },
    break_title_too_long: {
      label: "Invalid fields: title of 120 characters (limit 80)", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: base(now, "Rule breaker: this title is far too long for a card " + "and it keeps going ".repeat(4).slice(0, 120 - 52)) }),
    },
    break_no_expiry: {
      label: "Invalid fields: no expiresAt", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => { const c = base(now, "Rule breaker: no expiry"); delete c.expiresAt; return { card: c }; },
    },
    break_http_image: {
      label: "Invalid fields: image over plain http", reason: "invalid_card", expect: drop("invalid_card", "The phone must not load the image either."),
      build: (now) => ({ card: base(now, "Rule breaker: http image", { image: "http://example.com/tracking.jpg" }) }),
    },
    break_button_outside: {
      label: "Invalid fields: button that opens another website", reason: "invalid_card", expect: drop("invalid_card", "A button may only open the mini app at a path starting with one \"/\"."),
      build: (now) => ({ card: base(now, "Rule breaker: button to another site", { button: { label: { en: "Claim prize" }, path: "https://evil.example/claim" } }) }),
    },
    break_bad_id: {
      label: "Invalid fields: id with spaces and a slash", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: Object.assign(base(now, "Rule breaker: bad id"), { id: "bad id/" + Date.now().toString(36) }) }),
    },
    break_rating_stars: {
      label: "Invalid fields: rating with 10 stars (3 to 5)", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "rating", title: { en: "Rule breaker: 10 stars" }, stars: 10, expiresAt: hours(now, 2) } }),
    },
    break_text_maxlength: {
      label: "Invalid fields: text with maxLength 2000 (limit 500)", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "text", title: { en: "Rule breaker: write an essay" }, maxLength: 2000, expiresAt: hours(now, 2) } }),
    },
    break_status_current: {
      label: "Invalid fields: status at step 9 of 3", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "status", title: { en: "Rule breaker: step 9 of 3" }, steps: [{ label: "One" }, { label: "Two" }, { label: "Three" }], current: 8, expiresAt: hours(now, 2) } }),
    },
    break_multi_min_max: {
      label: "Invalid fields: multi_choice with min 3 and max 2", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: { type: "multi_choice", title: { en: "Rule breaker: min above max" }, min: 3, max: 2, options: [opt("a", "A"), opt("b", "B"), opt("c", "C")], expiresAt: hours(now, 2) } }),
    },
    break_answered_info: {
      label: "Invalid fields: an info card that claims an answer", reason: "invalid_card", expect: drop("invalid_card"),
      build: (now) => ({ card: base(now, "Rule breaker: answered info card", { answer: { value: "yes" } }) }),
    },
    break_expired: {
      label: "Already expired (an hour ago)", reason: "expired",
      expect: "The super app must **hide** it (expired cards are never shown, even from the cache). Not reported as dropped.",
      build: (now) => ({ card: base(now, "Rule breaker: expired an hour ago", { expiresAt: hours(now, -1) }) }),
    },
    break_html: {
      label: "HTML and a script in the text", reason: "html",
      expect: "Text is plain: the super app shows the tags **as typed** (or refuses the card as `invalid_card`); it never renders HTML or runs the script.",
      build: (now) => ({ card: base(now, "<b>Bold?</b> <script>alert(1)</script>", { body: { en: "<img src=x onerror=alert(1)> <a href=\"https://evil.example\">click</a>" } }) }),
    },
  };

  return { SAMPLES, BREAKERS, hours, opt };
});
