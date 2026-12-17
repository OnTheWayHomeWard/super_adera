"""Builds all.html: the whole guide on one page, in reading order, from the guide's own pages (so it never drifts).
Usage: python3 -I docs/guides/_tools/onepage.py super-app-payments index bridge endpoints card wallets testing errors checklist
Every page's ids become <page>--<id>, links between pages become #anchors, headings move one level down, and every page's
menu gets a "Whole guide on one page" link. Run it again after changing a page."""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sec, order = sys.argv[1], sys.argv[2:]
base = os.path.join(ROOT, sec)
pages = {p: open(os.path.join(base, p + ".html"), encoding="utf-8").read() for p in order}


def main_of(html):
    m = re.search(r"<main>(.*?)</main>", html, re.S).group(1)
    return re.sub(r'<div class="pager">.*?</div>\s*', "", m, flags=re.S)


def title_of(html):
    return re.sub(r"<[^>]+>", "", re.search(r"<h1[^>]*>(.*?)</h1>", html, re.S).group(1)).strip()


def rewrite(page, body):
    body = re.sub(r'\bid="([^"]+)"', lambda m: f'id="{page}--{m.group(1)}"', body)

    def link(m):
        target, _, frag = m.group(1).partition("#")
        if target.startswith(("http:", "https:", "mailto:")) or "/" in target:
            return m.group(0)
        if target == "":
            return f'href="#{page}--{frag}"'
        name = target[:-5] if target.endswith(".html") else None
        if name in pages:
            return f'href="#{name}--{frag}"' if frag else f'href="#{name}"'
        return m.group(0)
    body = re.sub(r'href="([^"]*)"', link, body)
    for n in (5, 4, 3, 2, 1):  # h1 -> h2, h2 -> h3 ...
        body = re.sub(rf"<(/?)h{n}\b", rf"<\1h{n + 1}", body)
    return body


sections = "".join(f'<section id="{p}" class="onepage-part">\n{rewrite(p, main_of(pages[p]))}\n</section>\n<hr>\n' for p in order)
guide = re.search(r'<a class="brand"[^>]*>(.*?)</a>', pages[order[0]]).group(1)
menu = "".join(f'<li><a href="#{p}">{title_of(pages[p])}</a></li>' for p in order)
head = pages[order[0]].split("<body>")[0].replace(re.search(r"<title>.*?</title>", pages[order[0]]).group(0), f"<title>Whole guide on one page | {guide}</title>")
top = re.search(r'<header class="topbar">.*?</header>', pages[order[0]], re.S).group(0)
script = re.search(r'<script src="app.js"></script>', pages[order[0]])
out = (head + "<body>\n" + top + '\n<div class="layout">\n<nav class="sidebar" aria-label="Parts of this guide">\n<h4>On this page</h4>\n<ul>'
       + menu + '</ul>\n<h4>Separate pages</h4>\n<ul><li><a href="index.html">Overview and contents</a></li></ul>\n</nav>\n<main>\n'
       + f'<h1>{guide}: the whole guide</h1>\n<p class="lead">Every part of this guide on one page, in reading order. Each part also has its own page to share.</p>\n'
       + sections + "</main>\n</div>\n" + (script.group(0) if script else "") + "\n</body>\n</html>\n")
open(os.path.join(base, "all.html"), "w", encoding="utf-8").write(out)

# a link to the one-page version in every page's menu (once)
for p, html in pages.items():
    if 'href="all.html"' in html:
        continue
    html = html.replace('</ul>\n</nav>', '</ul>\n<h4>Read it all</h4>\n<ul><li><a href="all.html">Whole guide on one page</a></li></ul>\n</nav>', 1)
    open(os.path.join(base, p + ".html"), "w", encoding="utf-8").write(html)
print("wrote", os.path.join(sec, "all.html"), "from", len(order), "pages")
