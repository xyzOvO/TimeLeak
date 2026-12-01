package com.chengliu.app.core

import java.util.Locale

/** 单条通配规则允许的 * 上限；再多会在热路径上形成指数级回溯（ReDoS）。 */
private const val MAX_WILDCARDS_PER_RULE = 4

/** 归一化一条域名规则；不是域名就丢掉。 */
fun normalizeDomain(raw: String): String? {
    var s = raw.trim().lowercase(Locale.ROOT)
    if (s.isEmpty()) return null
    if (s.startsWith("||")) s = s.removePrefix("||")
    if (s.endsWith("^")) s = s.dropLast(1)
    s = s.trimEnd('.').trim()
    s = s.trimStart('.')
    if (s.length < 3 || s.length > 253) return null
    if (!s.contains('.')) return null
    if (s.contains('/') || s.contains(':') || s.contains(' ') || s.contains('=') || s.contains('$')) return null
    // 通配：允许 * 作为标签片段（如 ad-*.com、profile*.se.360.cn、*.mmstat.com），
    // 但不再在这里剥掉 *. ——那会把「仅子域」放大成「含主域+所有兄弟域」。
    // 真正的匹配交给 Rules 里的 prefixWildcard / wildcard 正则。
    if (!s.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '*' }) return null
    // 纯 IP 不当域名规则
    if (s.all { it.isDigit() || it == '.' }) return null
    return s
}

/** 规则从哪来。界面上要能说清「是内置规则拦的，还是你自己加的」。 */
enum class RuleSource(val label: String) {
    BUILTIN("内置规则"),
    CUSTOM("手动拦截"),
    SUBSCRIPTION("导入订阅"),
    UNKNOWN("未知来源"),
}

/** 命中结果：命中的那条规则 + 它的来源。 */
data class Verdict(val rule: String, val source: RuleSource)

/**
 * 把常见订阅格式抽成域名集合。支持的来源：
 * - hosts：`0.0.0.0 域名` / `127.0.0.1 域名` / `::1 域名`
 * - AdGuard / AdBlock：`||域名^`（可带 `$option`）
 * - Clash / Subconverter：`DOMAIN-SUFFIX,域名,策略` / `DOMAIN,域名` / `DOMAIN-KEYWORD,关键词`
 * - Clash `payload:` 风格的 YAML 列表：`- '域名'` / `- "域名"` / `- 域名`
 * - 纯裸域名（一行一个）
 *
 * 跳过的：注释（`# ! ; [ @` 开头）、`PROCESS-NAME / IP-CIDR / GEOIP / SRC-IP / URL-REGEX`
 * 等非域名规则、以及 `DOMAIN-KEYWORD` 里没有点的关键词（避免把「ad」这类词当域名误拦）。
 */
object RuleParser {

    /**
     * 一次解析出「拦截」与「放行」两张表。
     *
     * `@@||domain^` 是 AdGuard 系的例外写法，含义是「这条不要拦」。分成两张表
     * 才能让内置档位自带的 110 条误拦修正真正生效——只认拦截行的话，强档会把
     * 不少正常站点一起干掉。
     */
    fun parseBoth(text: String): ParsedRules {
        if (text.isBlank()) return ParsedRules(emptyList(), emptyList())
        val blocked = ArrayList<String>()
        val allowed = ArrayList<String>()
        val skipped = ArrayList<Int>()
        var lineNo = 0
        for (raw in text.lineSequence()) {
            lineNo++
            val line = raw.trim()
            if (line.isEmpty()) continue
            // 注释行不算「跳过」：它们本来就不期待产出域名。
            if (line.startsWith("#") || line.startsWith("!") || line.startsWith(";")) continue
            val isAllow = line.startsWith("@@")
            val d = toDomain(if (isAllow) line.substring(2) else line)
            if (d == null) {
                skipped.add(lineNo)
                continue
            }
            if (isAllow) allowed.add(d) else blocked.add(d)
        }
        return ParsedRules(blocked, allowed, skipped)
    }

    fun parse(text: String): List<String> = parseBoth(text).blocked

    /** 单行 → 域名；不是域名规则就返回 null。 */
    fun toDomain(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        val first = s[0]
        if (first == '#' || first == '!' || first == ';' || first == '[' || first == '@') return null

        // Clash YAML payload 列表：`- 'domain'` / `- "domain"` / `- domain`
        if (s.startsWith("- ")) {
            s = s.substring(2).trim().trim('\'', '"').trim()
        }

        // Clash / Surge 规则集：DOMAIN-SUFFIX,host,REJECT / DOMAIN,host
        // DOMAIN-KEYWORD 必须单独处理：它是「域名包含关键词」，不是「等于某域名」。
        // 早先被通用 DOMAIN 分支吞掉后降级成精确域名，doubleclick.net 这类关键词
        // 只能拦主域、漏掉 ads.doubleclick.net —— 语义静默缩水。
        if (s.startsWith("DOMAIN-KEYWORD", ignoreCase = true)) {
            val parts = s.split(',')
            if (parts.size < 2) return null
            val kw = normalizeDomain(parts[1].trim().trim('\'', '"')) ?: return null
            // 关键词可出现在域名任意位置，包成前后通配；非法/无点关键词仍丢弃。
            return "*$kw*"
        }
        if (s.startsWith("DOMAIN", ignoreCase = true)) {
            val parts = s.split(',')
            if (parts.size < 2) return null
            return normalizeDomain(parts[1].trim().trim('\'', '"'))
        }
        // 非域名的 Clash/Surge 规则类型，整条跳过
        if (s.startsWith("PROCESS-NAME", ignoreCase = true) ||
            s.startsWith("IP-CIDR", ignoreCase = true) ||
            s.startsWith("GEOIP", ignoreCase = true) ||
            s.startsWith("SRC-IP", ignoreCase = true) ||
            s.startsWith("URL-REGEX", ignoreCase = true) ||
            s.startsWith("IP-ASN", ignoreCase = true) ||
            s.startsWith("USER-AGENT", ignoreCase = true) ||
            s.startsWith("AND", ignoreCase = true) ||
            s.startsWith("OR", ignoreCase = true) ||
            s.startsWith("NOT", ignoreCase = true)
        ) return null

        if (s.startsWith("||")) {
            val cut = s.indexOf('^').let { if (it > 0) it else s.length }
            s = s.substring(2, cut)
        } else if (s.startsWith("0.0.0.0 ") || s.startsWith("127.0.0.1 ") ||
            s.startsWith("::1 ") || s.startsWith(":: ")
        ) {
            val parts = s.split(Regex("\\s+"))
            if (parts.size < 2) return null
            s = parts[1]
        } else if (s.contains(' ')) {
            return null
        }
        return normalizeDomain(s)
    }
}

/** 解析结果：拦什么、放什么，一次读文件就分好。 */
data class ParsedRules(
    val blocked: List<String>,
    val allowed: List<String>,
    /** 解析失败的行号（1-based），供订阅格式变化诊断；注释 / 空行不计入。 */
    val skipped: List<Int> = emptyList(),
)

/**
 * 后缀匹配：从最具体的子域逐级向上，同级白名单优先于黑名单。
 * 用 HashSet + 剥标签，规则量在几万条以内时比引入 Trie 依赖更划算。
 *
 * 三份名单分开存，是为了让界面能说清「这条是内置规则拦的，还是你导进来的订阅拦的」。
 */
class RuleEngine {
    /**
     * 四份名单装进一个不可变快照。之前是 4 个独立 @Volatile 字段逐个赋值，
     * 切档 / 刷订阅的瞬间判定线程会读到「新黑名单 + 旧白名单」的混合状态，
     * 把本该放行的系统连通性探测域名误拦成 NXDOMAIN。
     */
    private data class Rules(
        val builtin: Set<String>,
        val custom: Set<String>,
        val subscription: Set<String>,
        val allowed: Set<String>,
        /** `*.foo.com` 只匹配子域，不匹配 foo.com 本身；值记真实来源，别一律报 BUILTIN。 */
        val prefixWildcard: Map<String, RuleSource>,
        /** 含中间/后缀 * 的规则，编译成正则（危险但必需，否则静默丢规则）。 */
        val wildcardBlock: List<Pair<Regex, RuleSource>>,
        val wildcardAllow: List<Regex>,
        /** `*.foo.com` 形式的放行规则；必须与拦截前缀分开，否则拦截前缀会被误当成放行。 */
        val allowPrefix: Set<String>,
    )

    @Volatile
    private var snapshot = Rules(emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(), emptyList(), emptyList(), emptySet())

    fun replace(
        builtinDomains: Collection<String>,
        customDomains: Collection<String>,
        subscriptionDomains: Collection<String>,
        allowlist: Collection<String>,
    ) {
        fun norm(c: Collection<String>) = c.mapNotNull { normalizeDomain(it) }.toHashSet()
        val b = norm(builtinDomains)
        val c = norm(customDomains)
        val sub = norm(subscriptionDomains)
        val allow = norm(allowlist)
        // 从所有集合里抽出通配规则：*. 前缀单独存，其余编译成正则。
        val prefix = HashMap<String, RuleSource>()
        val wBlock = ArrayList<Pair<Regex, RuleSource>>()
        for ((set, src) in listOf(b to RuleSource.BUILTIN, c to RuleSource.CUSTOM, sub to RuleSource.SUBSCRIPTION)) {
            for (d in set) {
                if (d.startsWith("*.")) {
                    // 同名前缀规则被多来源包含时，优先级 BUILTIN > CUSTOM > SUBSCRIPTION，
                    // 与下方精确规则的判序保持一致。
                    if (!prefix.containsKey(d.substring(2))) prefix[d.substring(2)] = src
                    continue
                }
                // 多星规则直接丢弃：*→.* 无上限时热路径上是回溯炸弹，少拦优于卡死。
                // DOMAIN-KEYWORD 转出来的是前后各一颗星（2 颗），仍在允许范围内。
                if (d.count { it == '*' } > MAX_WILDCARDS_PER_RULE) continue
                if (d.contains('*')) wBlock.add(wildcardRegex(d) to src)
            }
        }
        val wAllow = ArrayList<Regex>()
        val allowPrefix = HashSet<String>()
        for (d in allow) {
            if (d.startsWith("*.")) { allowPrefix.add(d.substring(2)); continue }
            if (d.count { it == '*' } > MAX_WILDCARDS_PER_RULE) continue
            if (d.contains('*')) wAllow.add(wildcardRegex(d))
        }
        snapshot = Rules(
            b.filterNot { it.startsWith("*.") || it.contains('*') }.toHashSet(),
            c.filterNot { it.startsWith("*.") || it.contains('*') }.toHashSet(),
            sub.filterNot { it.startsWith("*.") || it.contains('*') }.toHashSet(),
            allow.filterNot { it.startsWith("*.") || it.contains('*') }.toHashSet(),
            prefix, wBlock, wAllow, allowPrefix,
        )
    }

    /**
     * 把含 * 的域名编译成锚定正则。
     * - 首尾的 * 表示关键词可出现在任意子域片段（DOMAIN-KEYWORD），允许跨点号 → `.*`；
     * - 中间的 * 只匹配单个标签片段（ad-*.com 不该命中 ad-foo.bar.com）→ `[^.]*`。
     * 两端锚定 ^$ 保证不会子串误命中。
     */
    private fun wildcardRegex(pattern: String): Regex {
        val sb = StringBuilder("^")
        val last = pattern.length - 1
        for (i in pattern.indices) {
            val ch = pattern[i]
            if (ch != '*') {
                sb.append(Regex.escape(ch.toString()))
                continue
            }
            // 首尾星跨点号；中间星限制在单个标签内，消除跨点号误匹配与回溯面。
            sb.append(if (i == 0 || i == last) ".*" else "[^.]*")
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    /** 放行链：精确 / 前缀通配 / 正则通配，全程优先于拦截。 */
    private fun allowedBy(s: Rules, d: String): Boolean {
        var cursor: String? = d
        while (cursor != null) {
            if (s.allowed.contains(cursor)) return true
            val cur = cursor
            if (s.allowPrefix.any { cur.endsWith(".$it") }) return true
            val dot = cur.indexOf('.')
            if (dot < 0) break
            val next = cursor.substring(dot + 1)
            if (!next.contains('.')) break
            cursor = next
        }
        return s.wildcardAllow.any { it.matches(d) }
    }

    fun decide(name: String): Verdict? {
        val s = snapshot
        val d = normalizeDomain(name) ?: return null
        // 放行全程优先且具传递性：放行 example.com 后 ads.example.com 也放行。
        if (allowedBy(s, d)) return null
        var cursor: String? = d
        while (cursor != null) {
            if (s.builtin.contains(cursor)) return Verdict(cursor, RuleSource.BUILTIN)
            if (s.custom.contains(cursor)) return Verdict(cursor, RuleSource.CUSTOM)
            if (s.subscription.contains(cursor)) return Verdict(cursor, RuleSource.SUBSCRIPTION)
            // *.foo.com 只命中子域，不命中 foo.com 本身；来源按真实来源上报。
            val pwSrc = s.prefixWildcard[cursor]
            if (cursor.length < d.length && pwSrc != null) {
                return Verdict("*.$cursor", pwSrc)
            }
            val dot = cursor.indexOf('.')
            if (dot < 0) break
            val next = cursor.substring(dot + 1)
            // 别把 com / cn / net 这种公共后缀当规则
            if (!next.contains('.')) break
            cursor = next
        }
        // 中间/后缀通配规则
        for ((rx, src) in s.wildcardBlock) {
            if (rx.matches(d)) return Verdict(d, src)
        }
        return null
    }

    fun isBlocked(name: String): Boolean = decide(name) != null

    /**
     * 这个域名是不是被「放行规则」明确放过的。
     * 运行概览里的「被放行的域名数量」只统计这类域名，不统计所有正常查询，
     * 否则数字会等于 DNS 查询总数，毫无信息量。
     */
    fun isAllowed(name: String): Boolean {
        val s = snapshot
        val d = normalizeDomain(name) ?: return false
        return allowedBy(s, d)
    }

    fun count(): Int = snapshot.let { it.builtin.size + it.custom.size + it.subscription.size }
}
