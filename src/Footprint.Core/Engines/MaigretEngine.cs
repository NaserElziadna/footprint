using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// Maigret (https://github.com/soxoj/maigret), the largest open database (7,000+ active sites).
/// Ported from maigret/checking.py and error_detection.py:
///   - sites may inherit defaults from an "engine" template (lists concatenated, the site's scalars win,
///     dicts merged with the engine winning);
///   - site-specific "errors" markers and 403 (unless ignore403), 401, 429, 999 and 5xx mean "unknown";
///   - message: found when a presence string (or none are defined) appears and no absence string does;
///     status_code: found on 2xx; response_url: found on 2xx (redirects off) plus presence.
/// </summary>
public sealed partial class MaigretEngine : DatasetEngine
{
    private static readonly HashSet<string> NsfwTags = ["porn", "erotic", "webcam"];

    public override EngineInfo Info { get; } = new()
    {
        Id = "maigret",
        Title = "Maigret",
        ProjectUrl = "https://github.com/soxoj/maigret",
        License = "MIT",
        Description = "The largest open site database (7,000+ active sites), many via forum/wiki engine templates.",
    };

    public override DataSource Source { get; } = new(
        "maigret",
        "https://raw.githubusercontent.com/soxoj/maigret/HEAD/maigret/resources/data.json",
        "maigret-data.json");

    [GeneratedRegex("(?<!:)/+")]
    private static partial Regex DuplicateSlashes();

    /// <summary>A site entry after applying its engine template.</summary>
    internal sealed class Site
    {
        public string Name = "";
        public string? Url, UrlProbe, UrlMain, UrlSubpath, CheckType, RegexCheck, RequestMethod, Type, Protocol;
        public List<string> Presence = [], Absence = [], Tags = [], Protection = [];
        public Dictionary<string, string> Errors = new(), Headers = new(StringComparer.OrdinalIgnoreCase);
        public JsonElement? Payload;
        public bool Disabled, Ignore403;
        public int? Rank;
    }

    internal static Site Merge(string name, JsonElement site, JsonElement? engine)
    {
        var s = new Site { Name = name };
        void ApplyScalars(JsonElement e, bool overwrite)
        {
            string? Pick(string? current, string key) => overwrite || current is null ? e.Str(key) ?? current : current;
            s.Url = Pick(s.Url, "url");
            s.UrlProbe = Pick(s.UrlProbe, "urlProbe");
            s.UrlMain = Pick(s.UrlMain, "urlMain");
            s.UrlSubpath = Pick(s.UrlSubpath, "urlSubpath");
            s.CheckType = Pick(s.CheckType, "checkType");
            s.RegexCheck = Pick(s.RegexCheck, "regexCheck");
            s.RequestMethod = Pick(s.RequestMethod, "requestMethod");
            s.Type = Pick(s.Type, "type");
            s.Protocol = Pick(s.Protocol, "protocol");
            if (e.TryGetProperty("disabled", out var d) && (overwrite || !s.Disabled)) s.Disabled = d.ValueKind == JsonValueKind.True;
            if (e.TryGetProperty("ignore403", out var i) && (overwrite || !s.Ignore403)) s.Ignore403 = i.ValueKind == JsonValueKind.True;
            if (e.TryGetProperty("requestPayload", out var p) && p.ValueKind == JsonValueKind.Object && (overwrite || s.Payload is null))
                s.Payload = p.Clone();
        }

        ApplyScalars(site, overwrite: true);
        s.Presence.AddRange(site.StrList("presenseStrs"));
        s.Absence.AddRange(site.StrList("absenceStrs"));
        s.Tags.AddRange(site.StrList("tags"));
        s.Protection.AddRange(site.StrList("protection"));
        foreach (var (k, v) in site.StrDict("errors") ?? []) s.Errors[k] = v;
        foreach (var (k, v) in site.StrDict("headers") ?? []) s.Headers[k] = v;
        s.Rank = site.Int("alexaRank");

        if (engine is { } eng && eng.TryGetProperty("site", out var defaults))
        {
            ApplyScalars(defaults, overwrite: false);              // site's own scalars win
            s.Presence.AddRange(defaults.StrList("presenseStrs")); // lists are concatenated
            s.Absence.AddRange(defaults.StrList("absenceStrs"));
            s.Tags.AddRange(defaults.StrList("tags"));
            foreach (var (k, v) in defaults.StrDict("errors") ?? []) s.Errors[k] = v; // engine wins on dict keys
            foreach (var (k, v) in defaults.StrDict("headers") ?? []) s.Headers[k] = v;
        }
        return s;
    }

    internal static string Format(string template, Site s, string username) =>
        DuplicateSlashes().Replace(
            template.Replace("{urlMain}", s.UrlMain ?? "")
                .Replace("{urlSubpath}", s.UrlSubpath ?? "")
                .Replace("{username}", Uri.EscapeDataString(username)),
            "/");

    internal static CheckStatus Check(Site s, ProbeResponse r)
    {
        if (s.Errors.Keys.Any(k => r.Body.Contains(k, StringComparison.Ordinal))) return CheckStatus.Unknown;
        if ((r.Status == 403 && !s.Ignore403) || r.Status is 401 or 429 or 999 || r.Status >= 500) return CheckStatus.Unknown;
        var presence = s.Presence.Count == 0 || s.Presence.Any(p => r.Body.Contains(p, StringComparison.Ordinal));
        var ok = JsonHelpers.Is2xx(r.Status);
        return s.CheckType switch
        {
            "message" => presence && !s.Absence.Any(a => r.Body.Contains(a, StringComparison.Ordinal)) ? CheckStatus.Found : CheckStatus.NotFound,
            "status_code" => ok ? CheckStatus.Found : CheckStatus.NotFound,
            "response_url" => ok && presence ? CheckStatus.Found : CheckStatus.NotFound,
            _ => CheckStatus.Unknown,
        };
    }

    private static string CategoryFor(List<string> tags)
    {
        // Two-letter tags are countries (ru, de, us...); the first real tag is the category.
        foreach (var t in tags)
            if (t.Length > 2 && t is not "forum" and not "discussion") return t;
        return tags.FirstOrDefault(t => t.Length > 2) ?? "misc";
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var engines = new Dictionary<string, JsonElement>();
        if (root.TryGetProperty("engines", out var engs))
            foreach (var e in engs.EnumerateObject()) engines[e.Name] = e.Value.Clone();

        var list = new List<SiteDefinition>();
        foreach (var prop in root.GetProperty("sites").EnumerateObject())
        {
            JsonElement? engine = prop.Value.Str("engine") is { } en && engines.TryGetValue(en, out var tmpl) ? tmpl : null;
            var s = Merge(prop.Name, prop.Value, engine);
            if (s.Disabled || s.Url is null || s.CheckType is null) continue;
            if (!string.IsNullOrEmpty(s.Type) && s.Type != "username") continue; // other identifier kinds
            if (!string.IsNullOrEmpty(s.Protocol)) continue;                     // tor / i2p / dns gateways
            Regex? regex = null;
            if (s.RegexCheck is { } pattern)
            {
                try { regex = new Regex(pattern, RegexOptions.None, TimeSpan.FromMilliseconds(200)); }
                catch (ArgumentException) { }
            }
            var method = s.RequestMethod?.ToUpperInvariant() ?? "GET";
            var formBody = s.Headers.TryGetValue("Content-Type", out var ctype) && ctype.Contains("x-www-form-urlencoded");
            var site = s;
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = s.Name,
                Category = CategoryFor(s.Tags),
                Tags = s.Tags.Distinct().ToList(),
                Nsfw = s.Tags.Any(NsfwTags.Contains),
                Protection = s.Protection,
                Rank = s.Rank,
                AcceptsUsername = regex is null ? null : u => regex.IsMatch(u),
                ProfileUrl = u => Format(site.Url!, site, u),
                BuildRequest = u => new ProbeRequest(Format(site.UrlProbe ?? site.Url!, site, u))
                {
                    Method = new HttpMethod(method),
                    Headers = site.Headers,
                    Body = site.Payload is { } p ? BuildPayload(p, u, formBody) : null,
                    BodyContentType = formBody ? "application/x-www-form-urlencoded" : "application/json",
                    FollowRedirects = site.CheckType != "response_url",
                },
                Evaluate = (r, _) => Check(site, r),
            });
        }
        return list;
    }

    private static string BuildPayload(JsonElement payload, string username, bool form)
    {
        if (!form) return JsonHelpers.ReplaceInJson(payload, "{username}", username);
        return string.Join("&", payload.EnumerateObject().Select(p =>
            Uri.EscapeDataString(p.Name) + "=" +
            Uri.EscapeDataString(p.Value.ValueKind == JsonValueKind.String ? p.Value.GetString()!.Replace("{username}", username) : p.Value.GetRawText())));
    }
}
