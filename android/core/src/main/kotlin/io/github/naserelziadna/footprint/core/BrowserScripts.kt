package io.github.naserelziadna.footprint.core

import io.github.naserelziadna.footprint.core.ImageParsers.absolute
import io.github.naserelziadna.footprint.core.ImageParsers.items
import io.github.naserelziadna.footprint.core.engines.int
import io.github.naserelziadna.footprint.core.engines.isTrue
import io.github.naserelziadna.footprint.core.engines.parseOrNull
import io.github.naserelziadna.footprint.core.engines.prop
import io.github.naserelziadna.footprint.core.engines.str
import java.util.Base64

/** Asks Google Lens and TinEye from inside a browser view: how to start a search there, and how to read the answer. */
object BrowserScripts {
    sealed interface Answer {
        /** Nothing to read yet. */
        data object Waiting : Answer

        /** The page shows a robot check or asks for consent. */
        data object Check : Answer

        /** The page is open and waits for the picture. */
        data object Ready : Answer
        class Found(val findings: ImageFindings) : Answer
        class Failed(val reason: String) : Answer
    }

    /** Address of the first page, or null when [startPage] is to be shown instead. */
    fun startUrl(engine: ImageEngine): String? = if (engine == ImageEngine.TinEye) "https://tineye.com/" else null

    /** A page that posts the picture to Google as soon as it is opened. */
    fun startPage(jpeg: ByteArray): String = """
        <!DOCTYPE html><meta name="viewport" content="width=device-width">
        <form method="post" enctype="multipart/form-data" action="https://lens.google.com/v3/upload?hl=en"><input type="file" name="encoded_image" hidden></form>
        <script>
        const files = new DataTransfer();
        files.items.add(${file(jpeg)});
        document.querySelector("input").files = files.files;
        document.querySelector("form").submit();
        </script>
    """.trimIndent()

    /** To run about once a second; [read] understands what it returns. */
    fun poll(engine: ImageEngine): String = if (engine == ImageEngine.TinEye) TINEYE_POLL else GOOGLE

    /** To run when [read] says [Answer.Ready]. */
    fun send(jpeg: ByteArray): String = """
        (() => {
          const state = window.footprint = {};
          const form = new FormData();
          form.append("image", ${file(jpeg)});
          fetch("/api/v1/result_json/?sort=score&order=desc", { method: "POST", body: form })
            .then(r => r.ok ? r.json() : Promise.reject(new Error("TinEye answered HTTP " + r.status)))
            .then(j => { state.answer = { matches: (j.matches || []).slice(0, 100) }; })
            .catch(e => { state.error = e.message; });
        })()
    """

    fun read(engine: ImageEngine, result: String?): Answer {
        val json = result?.let(::parseOrNull) ?: return Answer.Waiting
        if (json.prop("check").isTrue()) return Answer.Check
        if (json.prop("ready").isTrue()) return Answer.Ready
        json.str("error")?.let { return Answer.Failed(it) }
        return when (engine) {
            ImageEngine.TinEye -> {
                val body = json.prop("answer") ?: return Answer.Waiting
                Answer.Found(ImageFindings(body.prop("matches").items().mapNotNull { m ->
                    val link = m.prop("backlinks").items().firstOrNull() ?: return@mapNotNull null
                    val url = absolute(link.str("backlink")) ?: absolute(link.str("url")) ?: return@mapNotNull null
                    ImageMatch(
                        engine, url, m.str("domain").orEmpty(), absolute(m.str("image_url")),
                        listOfNotNull(
                            m.int("width")?.let { w -> "$w×${m.int("height")}" }, link.str("crawl_date")?.let { "seen $it" },
                        ).joinToString(" · "),
                        exact = true,
                    )
                }))
            }
            else -> {
                val matches = json.prop("links").items().mapNotNull {
                    val url = absolute(it.str("url")) ?: return@mapNotNull null
                    ImageMatch(engine, url, it.str("title").orEmpty(), it.str("image")?.takeIf { i -> i.startsWith("https:") || i.startsWith("data:image/") })
                }
                if (matches.isEmpty()) Answer.Waiting else Answer.Found(ImageFindings(matches))
            }
        }
    }

    private fun file(jpeg: ByteArray) =
        """new File([Uint8Array.from(atob("${Base64.getEncoder().encodeToString(jpeg)}"), c => c.charCodeAt(0))], "image.jpg", { type: "image/jpeg" })"""

    /** Cloudflare's waiting page. It often passes by itself after a few seconds. */
    private const val CHALLENGE = """document.title === "Just a moment..." || !!document.querySelector("#challenge-form, #challenge-stage, #cf-challenge-running")"""

    /** Every link that leaves Google, with the text and picture next to it. */
    private const val GOOGLE = """
        (() => {
          if (location.pathname.startsWith("/sorry") || location.host.startsWith("consent.")) return { check: true };
          if (!/(^|\.)google\.[a-z.]+$/.test(location.host)) return {};
          const own = /(^|\.)(google\.[a-z.]+|gstatic\.com|googleusercontent\.com|googleadservices\.com)$/;
          const found = new Map();
          for (const a of document.querySelectorAll("a[href]")) {
            let url;
            try {
              url = new URL(a.href);
              const to = url.searchParams.get("imgrefurl") || (url.pathname === "/url" && (url.searchParams.get("url") || url.searchParams.get("q")));
              if (own.test(url.host) && to) url = new URL(to);
            } catch (e) { continue; }
            if (!/^https?:$/.test(url.protocol) || own.test(url.host)) continue;
            const text = (a.getAttribute("aria-label") || a.innerText || "").split("\n").map(s => s.trim()).filter(s => s.length > 2);
            const title = text.sort((x, y) => y.length - x.length)[0] || "";
            let image = null;
            for (let box = a, i = 0; box && i < 4 && !image; box = box.parentElement, i++) {
              const pictures = [...box.querySelectorAll("img")].filter(p => p.naturalWidth > 40);
              if (pictures.length > 1 && i > 0) break;
              if (pictures.length) image = pictures[0].currentSrc || pictures[0].src;
            }
            const old = found.get(url.href) || { url: url.href, title: "", image: null };
            if (title.length > old.title.length) old.title = title.slice(0, 200);
            old.image = old.image || image;
            found.set(url.href, old);
          }
          return { links: [...found.values()].slice(0, 150) };
        })()
    """

    /** TinEye's own page asks its server for JSON; [send] does the same from that page. */
    private const val TINEYE_POLL = """
        (() => {
          if ($CHALLENGE) return { check: true };
          if (location.host !== "tineye.com" || document.readyState !== "complete") return {};
          return window.footprint || { ready: true };
        })()
    """
}
