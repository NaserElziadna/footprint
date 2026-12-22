package io.github.naserelziadna.footprint.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Finds the profile picture in a found page. Pages can be megabytes long and come from anyone, so this only uses plain
 * text searches over short stretches, never a pattern that could backtrack across the page.
 */
object ProfilePicture {
    /** Where a site puts the picture when its preview image is missing or shows something else. */
    private val markers = mapOf(
        "tiktok.com" to listOf("\"avatarLarger\"", "\"avatarMedium\""),
        "pinterest.com" to listOf("\"image_xlarge_url\""),
        "instagram.com" to listOf("\"profile_pic_url_hd\"", "\"profile_pic_url\""),
        "threads.com" to listOf("\"profile_pic_url\""),
        "x.com" to listOf("\"profile_image_url_https\""),
        "dribbble.com" to listOf("class=\"profile-avatar\""),
        "dev.to" to listOf("crayons-avatar--3xl"),
        "flickr.com" to listOf("class=\"avatar no-menu person large"),
        "steamcommunity.com" to listOf("class=\"playerAvatarAutoSizeInner\""),
        "reddit.com" to listOf("\"snoovatar_img\"", "\"icon_img\""),
        "linktr.ee" to listOf("\"profilePictureUrl\""),
    )

    /** Field names used by the interfaces that many checks ask instead of the page. */
    private val jsonFields = listOf(
        "avatar_url", "avatarUrl", "avatar", "profile_pic_url_hd", "profile_pic_url", "profile_image_url", "profile_image",
        "profileImage", "profilePictureUrl", "profile_picture", "avatar_static", "icon_img", "picture", "photo", "logo",
    ).map { "\"$it\"" }

    /** Pictures that stand for the site and not for the person. */
    private val generic = listOf(
        "default", "logo", "open_graph", "opengraph", "og-image", "og_image", "ogimage", "share_image", "social-share", "placeholder",
        "banner", "favicon", "sprite", "blank.", "no-avatar", "noavatar", "no_avatar", "missing", "apple-touch", "anonymous",
        "-og.", "sharing", "share-", "/share/", "defpic", "app-icons", "/static/img/", "/static/images/", "ngl-big",
    )

    /** Pages that show the picture when the normal profile page does not. */
    fun pageFor(profileUrl: String, username: String): String = when (KnownSites.of(profileUrl)?.host) {
        "bsky.app" -> "https://public.api.bsky.app/xrpc/app.bsky.actor.getProfile?actor=" + if ('.' in username) username else "$username.bsky.social"
        "reddit.com" -> "https://www.reddit.com/user/$username/about.json"
        else -> profileUrl
    }

    /** For sites with a fixed address for everyone's picture. */
    fun direct(profileUrl: String, username: String): String? =
        if (profileUrl.toHttpUrlOrNull()?.host?.removePrefix("www.") == "github.com") "https://github.com/$username.png?size=400" else null

    fun find(body: String, pageUrl: String): String? {
        val known = KnownSites.of(pageUrl)?.host
        for (marker in markers[known].orEmpty()) after(body, marker)?.let { return it }
        val start = body.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return null
        if (body[start] == '{' || body[start] == '[') return jsonFields.firstNotNullOfOrNull { after(body, it, field = true) }
        return meta(body, "og:image", pageUrl) ?: meta(body, "twitter:image", pageUrl)
    }

    /** The first web address shortly after [marker]. For a JSON [field] it must be the field's own value. */
    private fun after(body: String, marker: String, field: Boolean = false): String? {
        val at = body.indexOf(marker)
        if (at < 0) return null
        val end = at + marker.length
        val part = body.substring(end, minOf(body.length, end + 1500)).replace("\\u002F", "/").replace("\\/", "/").replace("\\u0026", "&")
        if (field && !part.trimStart(' ', ':').startsWith("\"")) return null
        var slashes = part.indexOf("//")
        if (field && slashes > 12) return null
        while (slashes >= 0) {
            val from = if (slashes >= 6 && part.startsWith("https:", slashes - 6)) slashes - 6 else if (slashes >= 5 && part.startsWith("http:", slashes - 5)) slashes - 5 else slashes
            val url = part.substring(from).takeWhile { it !in "\"'()<> \n\t\\" }
            usable(url)?.let { return it }
            if (field) return null
            slashes = part.indexOf("//", from + url.length.coerceAtLeast(2))
        }
        return null
    }

    private fun meta(body: String, name: String, pageUrl: String): String? {
        var at = body.indexOf(name)
        var tries = 0
        while (at >= 0 && tries++ < 12) {
            val open = body.lastIndexOf('<', at)
            val close = body.indexOf('>', at)
            // "og:image:width" and the like describe the picture and are not its address.
            val exact = body.getOrNull(at + name.length)?.isLetterOrDigit() == false && body[at + name.length] != ':'
            if (exact && open >= 0 && close >= 0 && at - open < 2500 && close - at < 2500 && body.startsWith("<meta", open, ignoreCase = true)) {
                val tag = body.substring(open, close)
                val content = tag.indexOf("content=")
                val quote = tag.getOrNull(content + 8)
                if (content >= 0 && (quote == '"' || quote == '\'')) {
                    val value = Html.decode(tag.substring(content + 9).substringBefore(quote)).trim()
                    val full = pageUrl.toHttpUrlOrNull()?.resolve(value)?.toString() ?: value
                    if (value.isNotEmpty()) usable(full)?.let { return it }
                }
            }
            at = body.indexOf(name, at + name.length)
        }
        return null
    }

    private fun usable(raw: String): String? {
        val url = Html.decode(if (raw.startsWith("//")) "https:$raw" else raw)
        val parsed = url.toHttpUrlOrNull() ?: return null
        val path = parsed.encodedPath.lowercase()
        if (path.length < 2 || path.endsWith(".svg") || path.endsWith(".js") || path.endsWith(".css") || generic.any { it in path }) return null
        return url
    }
}
