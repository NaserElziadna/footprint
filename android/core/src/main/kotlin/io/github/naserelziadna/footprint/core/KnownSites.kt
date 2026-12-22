package io.github.naserelziadna.footprint.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The well-known networks. They are checked before everything else and shown first. */
object KnownSites {
    class Site(val name: String, val rank: Int, val host: String)

    /** Most important first: a display name, then the site's hosts with the current one in front. */
    private val list = """
        Instagram|instagram.com
        TikTok|tiktok.com
        X (Twitter)|x.com twitter.com
        Facebook|facebook.com fb.com
        YouTube|youtube.com
        Snapchat|snapchat.com
        Telegram|t.me telegram.me
        Reddit|reddit.com
        Threads|threads.com threads.net
        LinkedIn|linkedin.com
        Pinterest|pinterest.com
        Discord|discord.com discord.gg discordapp.com
        Twitch|twitch.tv
        GitHub|github.com
        WhatsApp|wa.me whatsapp.com
        Bluesky|bsky.app
        VK|vk.com vk.ru
        Tumblr|tumblr.com
        Spotify|spotify.com
        SoundCloud|soundcloud.com
        Steam|steamcommunity.com
        Medium|medium.com
        Quora|quora.com
        Patreon|patreon.com
        Linktree|linktr.ee
        Kick|kick.com
        Mastodon|mastodon.social
        Mastodon Online|mastodon.online
        Mastodon Cloud|mastodon.cloud
        mstdn.social|mstdn.social
        Flickr|flickr.com
        Vimeo|vimeo.com
        Behance|behance.net
        Dribbble|dribbble.com
        DeviantArt|deviantart.com
        ArtStation|artstation.com
        Pixiv|pixiv.net
        500px|500px.com
        VSCO|vsco.co
        Unsplash|unsplash.com
        Imgur|imgur.com
        Giphy|giphy.com
        9GAG|9gag.com
        Dailymotion|dailymotion.com
        Rumble|rumble.com
        Odysee|odysee.com
        BitChute|bitchute.com
        Bilibili|bilibili.com
        Weibo|weibo.com weibo.cn
        Douyin|douyin.com
        OK.ru|ok.ru
        Truth Social|truthsocial.com
        Gab|gab.com
        Gettr|gettr.com
        Parler|parler.com
        Minds|minds.com
        MeWe|mewe.com
        Clubhouse|clubhouse.com joinclubhouse.com
        BeReal|bere.al
        Lemon8|lemon8-app.com
        Likee|likee.video
        Triller|triller.co
        Ask.fm|ask.fm
        Tellonym|tellonym.me
        NGL|ngl.link
        CuriousCat|curiouscat.live curiouscat.me
        Badoo|badoo.com
        Tinder|tinder.com
        OkCupid|okcupid.com
        Tagged|tagged.com
        MySpace|myspace.com
        Taringa|taringa.net
        LiveJournal|livejournal.com
        Substack|substack.com
        WordPress|wordpress.com
        Blogger|blogspot.com blogger.com
        Wattpad|wattpad.com
        Goodreads|goodreads.com
        Letterboxd|letterboxd.com
        Last.fm|last.fm lastfm.com
        Bandcamp|bandcamp.com
        Mixcloud|mixcloud.com
        Audiomack|audiomack.com
        ReverbNation|reverbnation.com
        Smule|smule.com
        Genius|genius.com
        MyAnimeList|myanimelist.net
        AniList|anilist.co
        Trakt|trakt.tv
        IMDb|imdb.com
        Roblox|roblox.com
        Xbox|xbox.com xboxgamertag.com
        PlayStation|playstation.com psnprofiles.com
        Minecraft|namemc.com
        Chess.com|chess.com
        Lichess|lichess.org
        Itch.io|itch.io
        Epic Games|epicgames.com
        osu!|ppy.sh
        Speedrun.com|speedrun.com
        Product Hunt|producthunt.com
        Hacker News|news.ycombinator.com
        Stack Overflow|stackoverflow.com
        GitLab|gitlab.com
        Bitbucket|bitbucket.org
        DEV|dev.to
        Hashnode|hashnode.com hashnode.dev
        CodePen|codepen.io
        Replit|replit.com
        Kaggle|kaggle.com
        Hugging Face|huggingface.co
        LeetCode|leetcode.com
        HackerRank|hackerrank.com
        Keybase|keybase.io
        Gravatar|gravatar.com
        About.me|about.me
        Carrd|carrd.co
        Beacons|beacons.ai
        AllMyLinks|allmylinks.com
        Ko-fi|ko-fi.com
        Buy Me a Coffee|buymeacoffee.com
        Cash App|cash.app
        Venmo|venmo.com
        PayPal|paypal.me paypal.com
        Fiverr|fiverr.com
        Upwork|upwork.com
        Freelancer|freelancer.com
        Etsy|etsy.com
        eBay|ebay.com
        Depop|depop.com
        Poshmark|poshmark.com
        Vinted|vinted.com
        Strava|strava.com
        Duolingo|duolingo.com
        Tripadvisor|tripadvisor.com
        Couchsurfing|couchsurfing.com
        Disqus|disqus.com
        SlideShare|slideshare.net
        Scribd|scribd.com
        Issuu|issuu.com
        Academia.edu|academia.edu
        ResearchGate|researchgate.net
        Wikipedia|wikipedia.org
        Trello|trello.com
        Instructables|instructables.com
        Newgrounds|newgrounds.com
        Plurk|plurk.com
        XING|xing.com
        Naver|naver.com
        Habr|habr.com
        Pikabu|pikabu.ru
    """.trimIndent().lines()

    private val byHost: Map<String, Site> = buildMap {
        list.forEachIndexed { rank, line ->
            val hosts = line.substringAfter('|').split(' ')
            val site = Site(line.substringBefore('|'), rank, hosts[0])
            hosts.forEach { put(it, site) }
        }
    }

    val count get() = list.size

    /** The well-known site that [url] belongs to, also for subdomains such as "open.spotify.com". */
    fun of(url: String): Site? {
        var host = url.toHttpUrlOrNull()?.host ?: return null
        while (true) {
            byHost[host]?.let { return it }
            if ('.' !in host) return null
            host = host.substringAfter('.')
        }
    }

    fun isHost(host: String) = host in byHost

    /** Follows a site that changed its address: twitter.com becomes x.com. */
    fun currentHost(host: String) = byHost[host]?.host ?: host
}
