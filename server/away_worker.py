#!/usr/bin/env python3
"""
Desk Hub — AWAY 自动任务 Worker
=================================
当手机上报 AWAY（离开超过阈值）时由 server/main.py 的 hook_on_away 启动，依次做三件事：

  1. 巡检油画官网：本地文件统计 + 线上关键页面可达性检查
  2. 写 5 篇新博客（DashScope qwen 模型生成，按站点真实事实，套用现有博客模板）
  3. 更新 blog/index.html、sitemap.xml，打部署 zip，并把断点摘要注入服务端等待手机播报

运行：
  python3 away_worker.py --reason no_face_60s
依赖环境变量：
  DASHSCOPE_API_KEY        通义千问（DashScope）密钥
  OIL_SITE_DIR             站点目录（默认见下）
  DESK_HUB_SERVER          服务端地址（默认 http://127.0.0.1:8787）
  AWAY_MODEL               模型名（默认 qwen-plus）
"""

from __future__ import annotations

import argparse
import html as htmllib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from typing import Any

BASE_DIR = Path(__file__).resolve().parent
DESK_HUB_DIR = BASE_DIR.parent
JOBS_DIR = DESK_HUB_DIR / "away-jobs"

SITE_DIR = Path(
    os.environ.get(
        "OIL_SITE_DIR",
        "/Users/zhesu/WorkBuddy/2026-12-15-11-01-36/oil-gallery-tracking-deploy",
    )
)
SITE_URL = "https://crabartgallery.com"
SERVER_URL = os.environ.get("DESK_HUB_SERVER", "http://127.0.0.1:8787").rstrip("/")
MODEL = os.environ.get("AWAY_MODEL", "qwen-plus")
API_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
API_KEY = os.environ.get("DASHSCOPE_API_KEY", "")

TEMPLATE_BLOG = "blog/housewarming-gift-ideas-hand-painted-art.html"

# 选题池：优先产品线介绍，按顺序取尚未存在的 5 篇
TOPIC_POOL: list[dict[str, str]] = [
    {
        "slug": "cubist-abstract-paintings-for-modern-rooms",
        "category": "PRODUCT GUIDE",
        "image": "oil-06-cubist-rhythm.jpg",
        "alt": "Cubist Rhythm — hand-painted cubist abstract acrylic painting on canvas",
        "keyword": "cubist abstract paintings",
        "angle": (
            "Introduce our cubist and abstract acrylic paintings as a product line: what makes a cubist "
            "composition (fragmented shapes, multiple viewpoints, warm/cool blocks), how pieces like Cubist "
            "Rhythm, Cubist Cat, Cubist Heater, Golden Spiral and Amber Composition differ, which rooms and "
            "furniture styles they suit, how to hang one confidently, and how buying a hand-painted original "
            "works (made to order, sizes, price, shipping)."
        ),
    },
    {
        "slug": "cityscape-paintings-light-color-and-city-life",
        "category": "PRODUCT GUIDE",
        "image": "oil-03-city-sunset.jpg",
        "alt": "City at Sunset — hand-painted city skyline acrylic painting on canvas",
        "keyword": "cityscape paintings",
        "angle": (
            "Introduce our cityscape line — City at Sunset, Urban Passage, Monochrome City — as a way to keep "
            "a city you love on the wall. Talk about light in city scenes (dusk windows, reflections, rain-lit "
            "streets), where a cityscape works best (home office, hallway, living room, a gift for someone who "
            "moved away), and how to choose between warm sunset palettes and quieter monochrome scenes."
        ),
    },
    {
        "slug": "how-hand-painted-acrylic-canvas-art-is-made",
        "category": "INSIDE THE STUDIO",
        "image": "oil-01-forest-light.jpg",
        "alt": "Forest Light — hand-painted acrylic landscape on cotton canvas, made to order in Xiamen",
        "keyword": "hand-painted acrylic painting",
        "angle": (
            "Walk the reader through how a painting is made in our Xiamen studio: cotton canvas and acrylic "
            "paint, building layers, brushwork and palette-knife texture, the 7–10 day painting window, why "
            "each piece varies slightly, and what 'made to order, never printed' means in practice. Emphasise "
            "that it is 100% hand-painted acrylic — not oil, not a canvas print, not a giclée."
        ),
    },
    {
        "slug": "what-original-hand-painted-art-costs-and-why",
        "category": "BUYING GUIDE",
        "image": "oil-17-amber-composition.jpg",
        "alt": "Amber Composition — hand-painted acrylic abstract canvas, made to order from $260",
        "keyword": "original hand-painted painting price",
        "angle": (
            "Explain honestly what an original hand-painted canvas costs at our studio: 24 × 36 in is $260, "
            "36 × 48 in is $420, custom sizes $35 per square foot; free worldwide shipping with tracking; "
            "secure PayPal checkout; no hidden fees. Explain what that price includes (materials, hours of "
            "hand painting, packing, tracked shipping) and why it is not comparable to a mass-printed poster. "
            "Keep the tone plain and transparent, never salesy."
        ),
    },
    {
        "slug": "ocean-wave-paintings-hand-painted-sea-art",
        "category": "PRODUCT GUIDE",
        "image": "oil-12-breaking-wave.jpg",
        "alt": "Breaking Wave — hand-painted ocean wave seascape acrylic painting on canvas",
        "keyword": "ocean wave paintings",
        "angle": (
            "Introduce our wave and sea pieces — Breaking Wave and Blue Wave — as hand-painted acrylics for "
            "coastal, calm or beach-house interiors. Talk about the movement and colour of water, where a wave "
            "painting works (living room, bathroom-adjacent wall, bedroom, coastal rental), how to pair it "
            "with neutral furniture, and how it differs from a printed seascape poster."
        ),
    },
    {
        "slug": "forest-mountain-landscape-paintings-for-calm-rooms",
        "category": "PRODUCT GUIDE",
        "image": "oil-07-misty-river-valley.jpg",
        "alt": "Misty River Valley — hand-painted landscape acrylic painting on canvas",
        "keyword": "landscape paintings for living room",
        "angle": (
            "Introduce our landscape paintings — Forest Light, Mountain Reflection, Misty River Valley, "
            "Yellowstone Geyser — and explain how a landscape changes a room: depth, horizon lines, calm "
            "colour. Give practical placement advice and sizing (24 × 36 vs 36 × 48) and how to pick a scene "
            "that echoes the light in the room."
        ),
    },
    {
        "slug": "large-canvas-art-sizing-and-placement-guide",
        "category": "STYLING GUIDE",
        "image": "oil-09-northern-lights.jpg",
        "alt": "Northern Lights — large hand-painted aurora acrylic canvas painting",
        "keyword": "large canvas wall art",
        "angle": (
            "A practical sizing guide for large hand-painted canvases: when to choose 36 × 48 in, how high to "
            "hang above a sofa or bed, how wide a piece should be relative to furniture, and how to test a "
            "size on the wall before ordering (including our wall preview tool). Avoid repeating generic "
            "checklist content; keep it specific to our two standard sizes and custom sizing."
        ),
    },
    {
        "slug": "hand-painted-wall-art-for-renters-and-apartments",
        "category": "STYLING GUIDE",
        "image": "oil-14-monochrome-city.jpg",
        "alt": "Monochrome City — hand-painted abstract cityscape canvas for apartment walls",
        "keyword": "apartment wall art ideas",
        "angle": (
            "Help renters and apartment dwellers choose original hand-painted art: works that make a small "
            "flat feel finished, lighter packing and no glass to break, pieces that fit narrow walls, and how "
            "one painting can define a zone (desk, dining nook, bed). Mention sizes, hanging without damage "
            "where sensible, and our made-to-order process."
        ),
    },
    {
        "slug": "how-to-choose-a-painting-that-matches-your-room-colors",
        "category": "STYLING GUIDE",
        "image": "oil-15-golden-spiral.jpg",
        "alt": "Golden Spiral — hand-painted abstract acrylic painting with warm golden tones",
        "keyword": "painting that matches your room",
        "angle": (
            "Teach a simple, non-intimidating method for choosing a hand-painted canvas that works with a "
            "room's existing colours: pick one anchor colour already in the room, one accent you want more "
            "of, and let the painting repeat them. Give examples across our palettes (deep blues, warm "
            "ambers, monochrome greys) and explain how to send us colour context when ordering."
        ),
    },
    {
        "slug": "caring-for-an-original-acrylic-canvas-at-home",
        "category": "CARE GUIDE",
        "image": "oil-16-blue-wave.jpg",
        "alt": "Blue Wave — hand-painted acrylic wave canvas with layers of blue",
        "keyword": "acrylic canvas care",
        "angle": (
            "Practical care for a hand-painted acrylic canvas at home: why acrylic needs no varnish or glass, "
            "keeping it out of direct harsh sunlight, dusting with a dry soft cloth, avoiding moisture, safe "
            "handling when moving, and why it arrives ready to hang with low odour. Keep claims modest and "
            "practical — no medical or longevity guarantees."
        ),
    },
]

FACTS = """STUDIO FACTS (authoritative — use only these facts, never invent others):
- Brand: Crab Art Gallery (大青蟹艺术馆), an independent painting studio in Xiamen, China.
- Product: 100% hand-painted acrylic paintings on cotton canvas, painted by hand after the order is placed.
  They are NOT oil paintings, NOT canvas prints, NOT posters, NOT giclée prints. Each is a one-of-a-kind original.
- 17 works available as subjects: landscapes (Forest Light, Mountain Reflection, Misty River Valley, Yellowstone Geyser),
  cityscapes (City at Sunset, Urban Passage, Monochrome City), cosmic/night (Celestial Vortex, Northern Lights, Blue Moon),
  cubist/abstract (Cubist Rhythm, Cubist Cat, Cubist Heater, Golden Spiral, Amber Composition), ocean waves (Breaking Wave, Blue Wave).
- Sizes and prices: 24 × 36 in = $260; 36 × 48 in = $420; custom sizes $35 per square foot.
- Production: each canvas is painted to order in 7–10 days.
- Shipping: free worldwide shipping with tracking. Canvas is packed flat and protected.
- Payment: secure PayPal checkout.
- Custom commissions from a customer's photo are possible via /custom-painting.html.
- Arrives ready to hang, no glass, low odour, no waiting period before hanging.
- No reviews or ratings are displayed yet — never invent customer testimonials, ratings, awards, statistics, or limited-time discounts."""

SYSTEM_PROMPT = (
    "You are the in-house content writer for Crab Art Gallery. You write clear, warm, practical English "
    "(US) guides for people buying hand-painted acrylic art for their homes. You never exaggerate, never "
    "invent facts, and never use filler phrases. Reply with ONE valid JSON object only — no markdown, no "
    "code fences, no commentary, and do not use any tools."
)


def log(msg: str) -> None:
    print(f"[away-worker {time.strftime('%H:%M:%S')}] {msg}", flush=True)


# ---------------------------------------------------------------------------
# 1. 站点巡检
# ---------------------------------------------------------------------------
def allowed_hrefs() -> list[str]:
    urls: set[str] = {"/", "/#works", "/blog/"}
    for p in SITE_DIR.rglob("*.html"):
        rel = p.relative_to(SITE_DIR).as_posix()
        if rel.startswith("_") or "/_" in rel:
            continue
        if rel == "index.html":
            urls.add("/")
        elif rel.endswith("/index.html"):
            urls.add("/" + rel[: -len("index.html")])
        else:
            urls.add("/" + rel)
    # 只保留对写博客有用的链接，排序稳定
    keep_prefix = ("/", "/blog/", "/artworks/", "/landscape", "/cityscape", "/abstract", "/custom", "/wall-preview", "/policies")
    out = sorted(u for u in urls if u == "/" or u == "/#works" or u.startswith(keep_prefix))
    return out


def http_status(url: str, timeout: float = 8.0) -> tuple[int | None, str]:
    try:
        req = urllib.request.Request(
            url + ("&" if "?" in url else "?") + f"cb={int(time.time())}",
            headers={"User-Agent": "DeskJub-AwayWorker/1.0"},
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            final = resp.geturl()
            return resp.status, final
    except urllib.error.HTTPError as exc:
        return exc.code, str(exc)
    except Exception as exc:  # noqa: BLE001
        return None, str(exc)


def audit_site(job_dir: Path) -> dict[str, Any]:
    log("① 巡检油画网站 …")
    html_files = sorted(p for p in SITE_DIR.rglob("*.html") if not p.name.startswith("_"))
    arts = sorted(p.stem for p in (SITE_DIR / "artworks").glob("*.html"))
    blogs = sorted(p.name for p in (SITE_DIR / "blog").glob("*.html") if p.name != "index.html")
    sm = (SITE_DIR / "sitemap.xml").read_text(encoding="utf-8")
    sm_count = sm.count("<loc>")

    live_targets = [
        f"{SITE_URL}/",
        f"{SITE_URL}/sitemap.xml",
        f"{SITE_URL}/blog/",
        f"{SITE_URL}/custom-painting.html",
        f"{SITE_URL}/artworks/forest-light.html",
    ]
    live_results: list[dict[str, Any]] = []
    with ThreadPoolExecutor(max_workers=5) as ex:
        for url, (code, final) in zip(live_targets, ex.map(http_status, live_targets)):
            live_results.append({"url": url, "code": code, "final": final})

    report = [
        f"# 网站巡检报告 — {datetime.now().strftime('%Y-%m-%d %H:%M:%S')}",
        "",
        "## 本地文件",
        f"- HTML 页面总数：{len(html_files)}",
        f"- 作品页：{len(arts)}（{', '.join(arts)}）",
        f"- 博客文章：{len(blogs)} 篇（不含索引）",
        f"- sitemap URL 数：{sm_count}",
        "",
        "## 线上可达性（带时间戳绕过缓存）",
    ]
    for r in live_results:
        report.append(f"- {r['url']} → {r['code'] if r['code'] else 'FAILED'}  {r['final']}")
    report += [
        "",
        "## 本次动作",
        "- 从选题池选取现有博客未覆盖的 5 个产品线/购买/养护主题，按现有模板生成 5 篇新文章",
        "- 更新 blog/index.html 卡片列表与 sitemap.xml",
        "- 打包部署 zip 并通过 /handoff/inject 注入断点摘要",
    ]
    (job_dir / "01-site-audit.md").write_text("\n".join(report) + "\n", encoding="utf-8")
    log(f"巡检完成：{len(html_files)} 页 / {len(arts)} 作品 / {len(blogs)} 博客 / sitemap {sm_count} URL")
    return {"html_files": len(html_files), "artworks": len(arts), "blogs": len(blogs), "sitemap": sm_count, "live": live_results}


# ---------------------------------------------------------------------------
# 2. 生成 5 篇博客
# ---------------------------------------------------------------------------
def call_model(prompt: str, session_id: str) -> str:
    """调用本机已登录的 openclaw agent（非交互、独立 session）生成文本。"""
    import shutil
    import subprocess

    cli = os.environ.get("OPENCLAW_BIN") or shutil.which("openclaw") or "/Users/zhesu/.npm-global/bin/openclaw"
    full_prompt = f"{SYSTEM_PROMPT}\n\n{prompt}\n\nRemember: reply with the JSON object only."
    try:
        proc = subprocess.run(
            [
                cli,
                "agent",
                "--local",
                "--agent",
                "main",
                "--session-id",
                session_id,
                "--timeout",
                "280",
                "-m",
                full_prompt,
            ],
            cwd="/tmp",
            capture_output=True,
            text=True,
            timeout=300,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError("openclaw 调用超时") from exc
    out = (proc.stdout or "").strip()
    if proc.returncode != 0 and not out:
        raise RuntimeError(f"openclaw 退出码 {proc.returncode}: {(proc.stderr or '')[-300:]}")
    if not out:
        raise RuntimeError(f"openclaw 无输出: {(proc.stderr or '')[-300:]}")
    return proc.stdout


def extract_json(text: str) -> dict[str, Any]:
    text = text.strip()
    text = re.sub(r"^```(?:json)?\s*", "", text)
    text = re.sub(r"\s*```$", "", text)
    start = text.find("{")
    end = text.rfind("}")
    if start < 0 or end <= start:
        raise ValueError("模型输出里找不到 JSON")
    return json.loads(text[start : end + 1])


def build_prompt(topic: dict[str, str], hrefs: list[str]) -> str:
    links = ", ".join(hrefs)
    return f"""{FACTS}

TASK: Write one blog article for the Crab Art Gallery journal.
- Category: {topic['category']}
- Topic angle: {topic['angle']}
- Target keyword to use naturally: {topic['keyword']}

STYLE RULES:
- US English. Warm, plain, practical; first person plural ("we", "our studio"). No hype, no exclamation marks, no "in today's fast-paced world", no emoji.
- 6 sections, each an H2 and ONE paragraph of 80–115 words. Total body about 700–850 words.
- Inside paragraphs you may use only these HTML tags: <strong>...</strong>, <em>...</em>, <a href="/path">anchor</a>. Nothing else.
- Internal links: use ONLY paths from this list, 4–7 links total spread across sections: {links}
  For artwork links use /artworks/<slug>.html (e.g. /artworks/breaking-wave.html).
- FAQ: exactly 3 questions, answers 35–55 words, plain text (no HTML).
- Do not mention reviews, ratings, awards, discounts, or statistics. Do not invent delivery times beyond "7–10 days to paint" and tracked shipping.
- The article must genuinely introduce our paintings/products, not just generic decorating advice.

Return ONLY a JSON object with this exact shape:
{{
  "seo_title": "<= 52 characters, no brand suffix",
  "h1": "article headline, 6–12 words",
  "meta_description": "<= 155 characters, includes the target keyword",
  "hero_desc": "45–65 words, plain text, introduces what the reader will learn",
  "card_blurb": "<= 115 characters, plain text, for the blog index card",
  "keywords": ["3 to 5 short search phrases"],
  "sections": [{{"h2": "heading", "paragraphs": ["one paragraph"]}}],
  "faq": [{{"q": "question", "a": "answer"}}]
}}"""


def sanitize_inline(text: str, allowed: set[str]) -> str:
    """只保留 strong/em 和指向站内合法路径的 a 标签，其余转义。"""
    s = htmllib.escape(text, quote=False)
    s = s.replace("**", "")  # 去掉可能的 markdown 加粗标记
    # 还原允许的简单标签
    for tag in ("strong", "em"):
        s = s.replace(f"&lt;{tag}&gt;", f"<{tag}>").replace(f"&lt;/{tag}&gt;", f"</{tag}>")
    # 链接：合法 href 保留，否则只留文字
    def _repl_a(m: re.Match[str]) -> str:
        href, label = m.group(1), m.group(2)
        if href in allowed:
            return f'<a href="{href}">{label}</a>'
        return label

    s = re.sub(r'&lt;a href="([^"]+)"[^&]*?&gt;(.*?)&lt;/a&gt;', _repl_a, s)
    # 去掉任何残余的标签（只允许上面还原出来的那些）
    def _strip(m: re.Match[str]) -> str:
        tag = m.group(0)
        if re.fullmatch(r"</?(strong|em|a)( [^>]*)?>", tag):
            return tag
        return ""

    s = re.sub(r"<[^>]+>", _strip, s)
    return s.strip()


def sanitize_plain(text: str) -> str:
    return re.sub(r"<[^>]+>", "", text).strip()


def generate_one(topic: dict[str, str], hrefs: list[str]) -> dict[str, Any]:
    allowed = set(hrefs)
    last_err: Exception | None = None
    for attempt in range(3):
        try:
            raw = call_model(build_prompt(topic, hrefs), f"away-{topic['slug']}-{int(time.time())}")
            data = extract_json(raw)
            sections = data.get("sections") or []
            if len(sections) < 5:
                raise ValueError(f"sections 数量不足: {len(sections)}")
            faq = data.get("faq") or []
            if len(faq) < 3:
                raise ValueError(f"faq 数量不足: {len(faq)}")
            clean_sections = []
            for sec in sections[:7]:
                h2 = sanitize_plain(str(sec.get("h2", "")))
                paras = [sanitize_inline(str(p), allowed) for p in (sec.get("paragraphs") or []) if str(p).strip()]
                if h2 and paras:
                    clean_sections.append({"h2": h2, "paragraphs": paras})
            clean_faq = []
            for item in faq[:4]:
                q = sanitize_plain(str(item.get("q", "")))
                a = sanitize_plain(str(item.get("a", "")))
                if q and a:
                    clean_faq.append({"q": q, "a": a})
            if len(clean_sections) < 5 or len(clean_faq) < 3:
                raise ValueError("清洗后内容不足")
            post = {
                "slug": topic["slug"],
                "category": topic["category"],
                "image": topic["image"],
                "image_alt": topic["alt"],
                "seo_title": sanitize_plain(str(data.get("seo_title", ""))) or topic["slug"].replace("-", " ").title(),
                "h1": sanitize_plain(str(data.get("h1", ""))),
                "meta_description": sanitize_plain(str(data.get("meta_description", ""))),
                "hero_desc": sanitize_plain(str(data.get("hero_desc", ""))),
                "card_blurb": sanitize_plain(str(data.get("card_blurb", ""))),
                "keywords": [sanitize_plain(str(k)) for k in (data.get("keywords") or [])][:5],
                "sections": clean_sections,
                "faq": clean_faq,
            }
            if not post["h1"] or not post["hero_desc"]:
                raise ValueError("缺少 h1 / hero_desc")
            return post
        except Exception as exc:  # noqa: BLE001
            last_err = exc
            log(f"  [retry {attempt + 1}/3] {topic['slug']}: {exc}")
            time.sleep(2 + attempt * 2)
    raise RuntimeError(f"生成失败 {topic['slug']}: {last_err}")


# ---------------------------------------------------------------------------
# 3. 页面渲染
# ---------------------------------------------------------------------------
def json_ld(post: dict[str, Any], today: str) -> str:
    url = f"{SITE_URL}/blog/{post['slug']}.html"
    img = f"{SITE_URL}/assets/{post['image']}"
    graph = [
        {
            "@type": "ArtGallery",
            "@id": f"{SITE_URL}/#organization",
            "name": "大青蟹艺术馆 (Crab Art Gallery)",
            "url": f"{SITE_URL}/",
            "description": "Art studio in Xiamen, China producing 100% hand-painted acrylic paintings on canvas, made to order.",
            "email": "312621416@qq.com",
            "telephone": "+86-131-5925-3008",
            "address": {"@type": "PostalAddress", "addressLocality": "Xiamen", "addressCountry": "CN"},
        },
        {
            "@type": "WebSite",
            "@id": f"{SITE_URL}/#website",
            "url": f"{SITE_URL}/",
            "name": "Hand-Painted Acrylic Paintings | 大青蟹艺术馆",
            "publisher": {"@id": f"{SITE_URL}/#organization"},
            "inLanguage": "en",
        },
        {
            "@type": "BreadcrumbList",
            "@id": f"{url}#breadcrumb",
            "itemListElement": [
                {"@type": "ListItem", "position": 1, "name": "Home", "item": f"{SITE_URL}/"},
                {"@type": "ListItem", "position": 2, "name": "Blog", "item": f"{SITE_URL}/blog/"},
                {"@type": "ListItem", "position": 3, "name": post["h1"], "item": url},
            ],
        },
        {
            "@type": "BlogPosting",
            "@id": f"{url}#article",
            "headline": post["h1"],
            "description": post["meta_description"],
            "image": img,
            "datePublished": today,
            "dateModified": today,
            "inLanguage": "en",
            "author": {"@id": f"{SITE_URL}/#organization"},
            "publisher": {"@id": f"{SITE_URL}/#organization"},
            "mainEntityOfPage": {"@type": "WebPage", "@id": url},
            "about": post["keywords"][:4],
        },
    ]
    if post["faq"]:
        graph.append(
            {
                "@type": "FAQPage",
                "@id": f"{url}#faq",
                "mainEntity": [
                    {
                        "@type": "Question",
                        "name": f["q"],
                        "acceptedAnswer": {"@type": "Answer", "text": f["a"]},
                    }
                    for f in post["faq"]
                ],
            }
        )
    return json.dumps({"@context": "https://schema.org", "@graph": graph}, ensure_ascii=False, indent=2)


def esc_attr(s: str) -> str:
    return htmllib.escape(s, quote=True)


def render_post(tpl: str, post: dict[str, Any], today: str) -> str:
    url = f"{SITE_URL}/blog/{post['slug']}.html"
    img = f"{SITE_URL}/assets/{post['image']}"
    title_full = f"{post['seo_title']} | Crab Art Gallery"

    doc = tpl
    doc = re.sub(r"<title>.*?</title>", f"<title>{esc_attr(title_full)}</title>", doc, count=1, flags=re.S)
    doc = re.sub(
        r'<meta name="description" content="[^"]*">',
        f'<meta name="description" content="{esc_attr(post["meta_description"])}">',
        doc,
        count=1,
    )
    doc = re.sub(r'<link rel="canonical" href="[^"]*">', f'<link rel="canonical" href="{url}">', doc, count=1)
    doc = re.sub(r'<meta property="og:title" content="[^"]*">', f'<meta property="og:title" content="{esc_attr(post["h1"])}">', doc, count=1)
    doc = re.sub(r'<meta property="og:description" content="[^"]*">', f'<meta property="og:description" content="{esc_attr(post["meta_description"])}">', doc, count=1)
    doc = re.sub(r'<meta property="og:url" content="[^"]*">', f'<meta property="og:url" content="{url}">', doc, count=1)
    doc = re.sub(r'<meta property="og:image" content="[^"]*">', f'<meta property="og:image" content="{img}">', doc, count=1)
    doc = re.sub(r'<meta property="og:image:alt" content="[^"]*">', f'<meta property="og:image:alt" content="{esc_attr(post["image_alt"])}">', doc, count=1)
    doc = re.sub(r'<meta name="twitter:title" content="[^"]*">', f'<meta name="twitter:title" content="{esc_attr(post["h1"])}">', doc, count=1)
    doc = re.sub(r'<meta name="twitter:description" content="[^"]*">', f'<meta name="twitter:description" content="{esc_attr(post["meta_description"])}">', doc, count=1)
    doc = re.sub(r'<meta name="twitter:image" content="[^"]*">', f'<meta name="twitter:image" content="{img}">', doc, count=1)

    # JSON-LD：取最后一个（单个）块替换
    lds = list(re.finditer(r'<script type="application/ld\+json">.*?</script>', doc, flags=re.S))
    if lds:
        m = lds[-1]
        doc = doc[: m.start()] + '<script type="application/ld+json">\n' + json_ld(post, today) + "\n  </script>" + doc[m.end() :]

    # Hero
    def _hero(m: re.Match[str]) -> str:
        block = m.group(0)
        block = re.sub(r'<h1 class="hero-title">.*?</h1>', f'<h1 class="hero-title">{esc_attr(post["h1"])}</h1>', block, count=1, flags=re.S)
        block = re.sub(r'<p class="hero-desc">.*?</p>', f'<p class="hero-desc">{esc_attr(post["hero_desc"])}</p>', block, count=1, flags=re.S)
        block = re.sub(r'<img src="/assets/[^"]*" alt="[^"]*"', f'<img src="/assets/{post["image"]}" alt="{esc_attr(post["image_alt"])}"', block, count=1)
        return block

    doc = re.sub(r'<section class="hero">.*?</section>', _hero, doc, count=1, flags=re.S)

    # 正文
    body_parts = [f'<p class="blog-meta">{htmllib.escape(post["category"])} · Hand-painted acrylic · Xiamen studio</p>']
    for sec in post["sections"]:
        body_parts.append(f"<h2>{htmllib.escape(sec['h2'])}</h2>")
        for p in sec["paragraphs"]:
            body_parts.append(f"<p>{p}</p>")
    body_html = "\n      ".join(body_parts)
    doc = re.sub(
        r'(<div class="blog-body reveal">).*?(</div></div></section>)',
        lambda m: m.group(1) + "\n      " + body_html + "\n    " + m.group(2),
        doc,
        count=1,
        flags=re.S,
    )

    # FAQ
    faq_html = "\n".join(
        f"        <details><summary>{htmllib.escape(f['q'])}</summary><p>{htmllib.escape(f['a'])}</p></details>"
        for f in post["faq"]
    )
    doc = re.sub(
        r'(<div class="blog-faq reveal">).*?(</div></div></section>)',
        lambda m: m.group(1) + "\n      <h3>Common questions</h3>\n" + faq_html + "\n    " + m.group(2),
        doc,
        count=1,
        flags=re.S,
    )

    return doc


def card_html(post: dict[str, Any]) -> str:
    return (
        f'      <a class="blog-card reveal" href="/blog/{post["slug"]}.html">\n'
        f'        <img src="/assets/{post["image"]}" alt="{esc_attr(post["image_alt"])}" loading="lazy">\n'
        f'        <div class="blog-card-body">\n'
        f'          <p class="eyebrow">{htmllib.escape(post["category"])}</p>\n'
        f'          <h3>{htmllib.escape(post["h1"])}</h3>\n'
        f'          <p>{htmllib.escape(post["card_blurb"])}</p>\n'
        f"        </div>\n"
        f"      </a>\n"
    )


# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------
def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--reason", default="away")
    args = parser.parse_args()

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    job_dir = JOBS_DIR / stamp
    job_dir.mkdir(parents=True, exist_ok=True)
    started = time.time()
    log(f"启动（reason={args.reason}），站点目录 {SITE_DIR}")

    if not SITE_DIR.is_dir():
        log(f"站点目录不存在: {SITE_DIR}")
        return 2
    tpl_path = SITE_DIR / TEMPLATE_BLOG
    if not tpl_path.exists():
        log(f"模板不存在: {tpl_path}")
        return 2

    # 1) 巡检
    audit = audit_site(job_dir)

    # 2) 选 5 个未写过的选题并生成
    existing = {p.stem for p in (SITE_DIR / "blog").glob("*.html")}
    topics = [t for t in TOPIC_POOL if t["slug"] not in existing]
    if len(topics) < 5:
        log(f"选题池剩余不足 5 个（剩 {len(topics)}）")
        return 3
    topics = topics[:5]
    log("② 生成 5 篇博客：" + " / ".join(t["slug"] for t in topics))
    hrefs = allowed_hrefs()
    posts: list[dict[str, Any]] = []
    with ThreadPoolExecutor(max_workers=3) as ex:
        futures = [ex.submit(generate_one, t, hrefs) for t in topics]
        for t, fut in zip(topics, futures):
            try:
                post = fut.result()
                posts.append(post)
                log(f"  ✓ {t['slug']} — {post['h1']}")
            except Exception as exc:  # noqa: BLE001
                log(f"  ✗ {t['slug']} 生成失败: {exc}")

    if len(posts) < 5:
        log(f"只成功 {len(posts)} 篇，未写回站点")
        (job_dir / "result.json").write_text(json.dumps({"ok": False, "error": "generation incomplete"}, ensure_ascii=False, indent=2), encoding="utf-8")
        return 4

    # 3) 写回站点
    log("③ 写入博客页 / 索引 / sitemap …")
    today = datetime.now().strftime("%Y-%m-%d")
    tpl = tpl_path.read_text(encoding="utf-8")
    written: list[str] = []
    for post in posts:
        out_path = SITE_DIR / "blog" / f"{post['slug']}.html"
        out_path.write_text(render_post(tpl, post, today), encoding="utf-8")
        written.append(f"blog/{post['slug']}.html")

    # 更新 blog/index.html：新卡片插到网格最前
    idx_path = SITE_DIR / "blog" / "index.html"
    idx_html = idx_path.read_text(encoding="utf-8")
    marker = '<div class="blog-grid">'
    if marker in idx_html:
        pos = idx_html.find(marker) + len(marker)
        idx_html = idx_html[:pos] + "\n" + "".join(card_html(p) for p in posts) + idx_html[pos:]
        idx_path.write_text(idx_html, encoding="utf-8")
        written.append("blog/index.html")
    else:
        log("警告：blog/index.html 里没有找到 .blog-grid 容器")

    # 更新 sitemap.xml
    sm_path = SITE_DIR / "sitemap.xml"
    sm = sm_path.read_text(encoding="utf-8")
    new_entries = []
    for post in posts:
        loc = f"{SITE_URL}/blog/{post['slug']}.html"
        if loc not in sm:
            new_entries.append(
                f"  <url>\n    <loc>{loc}</loc>\n    <changefreq>monthly</changefreq>\n    <priority>0.6</priority>\n  </url>\n"
            )
    if new_entries and "</urlset>" in sm:
        sm = sm.replace("</urlset>", "".join(new_entries) + "</urlset>")
        sm_path.write_text(sm, encoding="utf-8")
        written.append("sitemap.xml")

    # 4) 打包 zip（与历史部署包一致：顶层带站点目录名）
    zip_name = f"oil-gallery-blog-auto-{stamp}.zip"
    zip_path = SITE_DIR.parent / zip_name
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        for rel in written:
            zf.write(SITE_DIR / rel, f"{SITE_DIR.name}/{rel}")
    log(f"打包完成：{zip_path}")

    job_log = "\n".join(
        [
            f"# AWAY 自动任务记录 — {stamp}",
            f"- 原因：{args.reason}",
            f"- 用时：{int(time.time() - started)} 秒",
            f"- 巡检：{audit['html_files']} 页 / {audit['artworks']} 作品 / {audit['blogs']} 博客 / sitemap {audit['sitemap']} URL",
            f"- 新文章（{len(posts)}）：",
            *[f"  - [{p['h1']}](/blog/{p['slug']}.html) — {p['category']}" for p in posts],
            f"- 部署包：`{zip_path.name}`（{zip_path.stat().st_size // 1024} KB）",
            "",
            "## 标题与描述",
            *[f"- **{p['h1']}**\n  - title: {p['seo_title']} | Crab Art Gallery\n  - desc: {p['meta_description']}" for p in posts],
        ]
    )
    (job_dir / "report.md").write_text(job_log + "\n", encoding="utf-8")
    (job_dir / "posts.json").write_text(json.dumps(posts, ensure_ascii=False, indent=2), encoding="utf-8")

    # 5) 注入断点摘要，供手机回座时播报（3 句以内）
    titles = "、".join(p["h1"].split(":")[0].split("—")[0].strip() for p in posts)
    summary = (
        f"你离开的这段时间里，我巡检了官网（{audit['html_files']} 个页面、{audit['artworks']} 件作品、{audit['blogs']} 篇博客），"
        f"并新写了 5 篇介绍产品的博客：{titles}。"
        f"已更新博客列表和 sitemap，打成部署包 {zip_name}，等你上传到 Cloudflare。要现在看吗？"
    )
    payload = json.dumps({"summary": summary, "pending_count": len(posts)}, ensure_ascii=False).encode("utf-8")
    try:
        req = urllib.request.Request(
            f"{SERVER_URL}/handoff/inject",
            data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            ok = resp.status == 200
        log("断点摘要已注入服务端" if ok else "断点注入返回异常")
    except Exception as exc:  # noqa: BLE001
        ok = False
        log(f"断点注入失败（服务端未启动？）: {exc}")

    latest = {
        "ok": True,
        "stamp": stamp,
        "reason": args.reason,
        "duration_sec": int(time.time() - started),
        "titles": [p["h1"] for p in posts],
        "zip": str(zip_path),
        "zip_name": zip_name,
        "report": str(job_dir / "report.md"),
        "audit": {"live_failures": sum(1 for r in audit["live"] if r["code"] != 200)},
        "handoff_injected": ok,
        "finished_at": int(time.time()),
    }
    JOBS_DIR.mkdir(parents=True, exist_ok=True)
    try:
        (JOBS_DIR / "latest.json").write_text(json.dumps(latest, ensure_ascii=False, indent=2), encoding="utf-8")
    except OSError as exc:
        log(f"写 latest.json 失败（忽略）: {exc}")
    log(f"全部完成，用时 {int(time.time() - started)} 秒")
    return 0


if __name__ == "__main__":
    sys.exit(main())
