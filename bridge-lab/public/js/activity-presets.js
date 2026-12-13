// Ready-made activities for the composer and the test catalogue (group AC).
//   SAMPLES   one good card of each of the 8 types, plus per-user variants: the super app must show and answer them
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

  return { SAMPLES, hours, opt };
});
