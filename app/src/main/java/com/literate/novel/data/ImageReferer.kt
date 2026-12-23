package com.literate.novel.data

/**
 * Referer many provider CDNs demand before serving an image, chosen
 * by the image host (not substring-matching the whole URL, which a
 * query string could spoof). Unknown hosts get a same-site Referer:
 * many CDNs (e.g. komiktap) reject hotlinks without one.
 */
internal fun imageRefererFor(url: String): String? {
    val host = runCatching { java.net.URL(url).host?.lowercase() }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return when {
        host == "nhentai.net" || host.endsWith(".nhentai.net") ->
            "https://nhentai.net/"
        host.contains("mangasusuku") -> "https://mangasusuku.com/"
        host.contains("shinigami") -> "https://s1.shinigami.mx/"
        host.contains("readdetectiveconan.com") || host.contains("mangapill") ->
            "https://mangapill.com/"
        host.contains("komiku") -> "https://komiku.org/"
        host.contains("pstatic.net") || host.contains("webtoons.com") ->
            "https://www.webtoons.com/"
        host.contains("weebcentral.com") || host.contains("compsci88.com") ||
            host.contains("lastation.us") -> "https://weebcentral.com/"
        host.contains("komikindo") || host.endsWith(".lol") ||
            host.endsWith(".asia") -> "https://komikindo.ch/"
        host.contains("wurmz.net") || host.contains("klikcdn.com") ||
            host.contains("uqni.net") -> "https://wurmz.net/"
        host.contains("ranahnovel.com") -> "https://ranahnovel.com/"
        host.contains("indowebnovel.id") -> "https://indowebnovel.id/"
        host.contains("kakuyomu.jp") -> "https://kakuyomu.jp/"
        host.contains("ruenovel.site") -> "https://ruenovel.site/"
        host.contains("wikia.nocookie.net") || host.contains("fandom.com") ->
            "https://www.fandom.com/"
        else -> "https://$host/"
    }
}
