# -*- coding: utf-8 -*-
"""从强档里挑出「语义上确定是广告/追踪」的子域，补到中档之上，生成推荐档。

为什么不用全量强档：强档 9.6 万条里含大量共享 CDN 与基础设施子域
（cloudfront / akamai / amazonaws / fastly 等），整档启用会让个把小众站的
图片或脚本一起断掉。这里只保留命名带 ad/track/analytics/beacon/bid 这类
语义后缀的条目 —— 误伤面仍然只有「精确子域」。

产物：
  rules/supplement.txt                       本次新增的补强包（可审计的差集）
  app/src/main/assets/rules/recommended.txt  中档 + 补强包（应用直接读这一份）
"""
import os, re

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC_STRONG = os.path.join(HERE, "strong.txt")
SRC_MEDIUM = os.path.join(HERE, "medium.txt")
OUT_SUPP = os.path.join(HERE, "supplement.txt")
OUT_RECO = os.path.join(ROOT, "app", "src", "main", "assets", "rules", "recommended.txt")

AD = re.compile(r"(^|[.\-])(ad|ads|advert|adserver|adservice|adtech|track|tracker|tracking|"
                r"analytics|analytic|stat|stats|beacon|pixel|collect|metric|metrics|bid|bids|"
                r"dsp|ssp|rtb|promo|promote|imp|impression|click|clk|tk|cm|log)([.\-]|$)")
INFRA = re.compile(r"(cloudfront\.net|akamai|akamaized|fastly|amazonaws\.com|azureedge|"
                   r"cloudflare|googleapis\.com|gstatic\.com|jsdelivr|unpkg|githubusercontent|"
                   r"alicdn\.com|bdstatic\.com|qhimg\.com|myqcloud\.com)")


def hosts(path):
    out = set()
    for line in open(path, encoding="utf-8", errors="ignore"):
        m = re.match(r"^\|\|([^\^/]+)\^?", line.strip())
        if m:
            out.add(m.group(1).lower())
    return out


def covered(host, base):
    parts = host.split(".")
    return any(".".join(parts[i:]) in base for i in range(len(parts) - 1))


strong = hosts(SRC_STRONG)
medium = hosts(SRC_MEDIUM)
extra = [h for h in strong if not covered(h, medium)]
picked = sorted(h for h in extra if AD.search(h) and not INFRA.search(h))

medium_lines = [l.rstrip("\n") for l in open(SRC_MEDIUM, encoding="utf-8", errors="ignore")]
medium_rules = [l for l in medium_lines if l and not l.startswith("!")]
excepts = [l for l in medium_lines if l.startswith("@@")]


def norm(host):
    """与 RuleParser.normalizeDomain 对齐：保留 * 通配，不再剥掉 *. 前缀。"""
    h = host.strip().lower().strip(".")
    if h.startswith("*."):
        pass  # 前缀通配是合法规则，保留标记
    if len(h) < 3 or "." not in h:
        return ""
    if any(c in h for c in "/:= $"):
        return ""
    if not all(c.isalnum() or c in ".-_*" for c in h):
        return ""
    if all(c.isdigit() or c == "." for c in h):
        return ""
    return h


medium_hosts = {norm(re.match(r"^\|\|([^\^/]+)", l).group(1)) for l in medium_rules
                if re.match(r"^\|\|([^\^/]+)", l)}
medium_hosts.discard("")
total_hosts = medium_hosts | set(picked)

with open(OUT_SUPP, "w", encoding="utf-8", newline="\n") as f:
    f.write("!Title: Time Leak 补强包 · 广告与追踪子域\n")
    f.write("!Description: 从强档里挑出命名明确属于广告/追踪的子域，排除共享 CDN 与基础设施\n")
    f.write("!Source: anti-AD 20261105074937 (https://github.com/privacy-protection-tools/anti-AD)\n")
    f.write("!Rules: %d\n!\n" % len(picked))
    for h in picked:
        f.write("||%s^\n" % h)

with open(OUT_RECO, "w", encoding="utf-8", newline="\n") as f:
    total = len(total_hosts)
    f.write("!Title: Time Leak 分级规则 · 推荐档\n")
    f.write("!Description: 中档 %d 条 + 补强包 %d 条（广告/追踪子域，排除共享 CDN）\n"
            % (len(medium_hosts), len(picked)))
    f.write("!Source: anti-AD 20261105074937 (https://github.com/privacy-protection-tools/anti-AD)\n")
    f.write("!Rules: %d\n!\n" % total)
    seen = set()
    for line in medium_rules + ["||%s^" % h for h in picked]:
        if line in seen:
            continue
        seen.add(line)
        f.write(line + "\n")

# 防漂移：按 RuleParser 口径复算，文件头 !Rules 必须等于实际生效的拦截条数
parsed_block = set()
for line in medium_rules + ["||%s^" % h for h in picked]:
    m = re.match(r"^\|\|([^\^/]+)", line)
    if m:
        d = norm(m.group(1))
        if d:
            parsed_block.add(d)
assert len(parsed_block) == total, ("header drift", len(parsed_block), total)

print("medium rules", len(medium_rules), "medium hosts", len(medium_hosts), "exceptions", len(excepts))
print("strong", len(strong), "extra", len(extra), "picked", len(picked))
print("recommended total", len(total_hosts))
