using System.Reflection;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>How a simple URL-list tool decides that an account exists.</summary>
public enum ListRule
{
    /// <summary>Final status is exactly 200.</summary>
    Status200,
    /// <summary>Final status is below 400 (requests' raise_for_status).</summary>
    Ok,
    /// <summary>Anything but 404.</summary>
    Not404,
    /// <summary>None of the markers appear (a "url:" marker is matched against the final URL).</summary>
    Absent,
    /// <summary>A marker appears.</summary>
    Present,
    /// <summary>sagemode: status 200, the username is on the page, and no soft-404 phrase is.</summary>
    Soft404,
    /// <summary>Aliens Eye style profile-page heuristic.</summary>
    Heuristic,
}

public sealed record ListSite(string Name, string Url, ListRule Rule)
{
    public IReadOnlyList<string> Markers { get; init; } = [];
    public string? Profile { get; init; }
    public bool NoRedirects { get; init; }
    /// <summary>For marker rules: a final 404 also means "missing".</summary>
    public bool MissingOn404 { get; init; }
    public bool Nsfw { get; init; }
}

/// <summary>
/// Shared machinery for the tools whose sites are plain URL lists with one global rule
/// (sagemode, thorndyke, Search4, GhostTrack, NicknameFinder, Gideon, netizenship, Userrecon, Arina, Aliens Eye).
/// These rules are crude, so these engines are opt-in; Footprint's control check removes most false positives.
/// </summary>
public static partial class UrlLists
{
    /// <summary>sagemode's soft-404 indicators (sagemode.py).</summary>
    public static readonly string[] Soft404Indicators =
    [
        "This profile could not be found", "Sorry, this user was not found", "Page Not Found", "the profile was either removed ",
        "The specified profile could not be found", "doesn&apos;t&nbsp;exist", "This page doesn't exist", "404 Not Found",
        "Sorry, nobody on Reddit goes by that name", "The person may have been banned or the username is incorrect.",
        "Some error occured while loading page for you. Please try again", "No longer a registered user",
        "No user ID specified or user does not exist!", "user does not exist", "User not found.",
        "An error was encountered while processing your request", "Sorry, the page you were looking for doesn’t exist",
        "Wikipedia does not have a", "We could not find the page you were looking for, so we found something to make you laugh to make up for it",
        "Not Found!", "\"statusMsg\":\"\",\"needFix\"",
    ];

    private static readonly string[] ErrorWords =
        ["not found", "doesn't exist", "does not exist", "no such user", "page unavailable", "isn't available", "couldn't find", "could not be found", "404"];

    private static readonly string[] ProfileWords =
        ["followers", "following", "joined", "member since", "posts", "profile", "about me", "subscribers"];

    [GeneratedRegex(@"<title[^>]*>([\s\S]*?)</title>", RegexOptions.IgnoreCase)]
    private static partial Regex Title();

    [GeneratedRegex(@"<meta[^>]+property=[""']og:type[""'][^>]+content=[""']profile", RegexOptions.IgnoreCase)]
    private static partial Regex OgProfile();

    [GeneratedRegex(@"""@type""\s*:\s*""(Person|ProfilePage)""", RegexOptions.IgnoreCase)]
    private static partial Regex JsonLdPerson();

    private static string Fill(string template, string u) => template.Replace("{u}", u);

    public static CheckStatus Evaluate(ListSite site, ProbeResponse r, string username)
    {
        switch (site.Rule)
        {
            case ListRule.Status200: return r.Status == 200 ? CheckStatus.Found : CheckStatus.NotFound;
            case ListRule.Ok: return r.Status < 400 ? CheckStatus.Found : CheckStatus.NotFound;
            case ListRule.Not404: return r.Status != 404 ? CheckStatus.Found : CheckStatus.NotFound;
            case ListRule.Absent:
            case ListRule.Present:
                if (site.MissingOn404 && r.Status == 404) return CheckStatus.NotFound;
                var hit = site.Markers.Any(m => m.StartsWith("url:", StringComparison.Ordinal)
                    ? r.FinalUrl.Contains(Fill(m[4..], username), StringComparison.OrdinalIgnoreCase) ||
                      (r.Location?.Contains(Fill(m[4..], username), StringComparison.OrdinalIgnoreCase) ?? false)
                    : r.Body.Contains(Fill(m, username), StringComparison.Ordinal));
                return (site.Rule == ListRule.Present) == hit ? CheckStatus.Found : CheckStatus.NotFound;
            case ListRule.Soft404:
                if (r.Status != 200 || !r.Body.Contains(username, StringComparison.OrdinalIgnoreCase)) return CheckStatus.NotFound;
                var title = (Title().Match(r.Body) is { Success: true } t ? t.Groups[1].Value : "").Trim().ToLowerInvariant();
                var soft = Soft404Indicators.Any(i => r.Body.Contains(i, StringComparison.OrdinalIgnoreCase)) ||
                           title is "instagram" or "patreon logo" || title.Contains("sign in");
                return soft ? CheckStatus.NotFound : CheckStatus.Found;
            case ListRule.Heuristic:
                return Heuristic(r, username);
            default:
                return CheckStatus.Unknown;
        }
    }

    /// <summary>
    /// A small port of Aliens Eye's heuristic score (core/features.py _heuristic_score), without its ML model.
    /// </summary>
    internal static CheckStatus Heuristic(ProbeResponse r, string username)
    {
        if (r.Status is 404 or 410) return CheckStatus.NotFound;
        if (r.Status != 200) return CheckStatus.Unknown;
        var body = r.Body.Length > 300_000 ? r.Body[..300_000] : r.Body;
        var lower = body.ToLowerInvariant();
        var user = username.ToLowerInvariant();
        var title = (Title().Match(body) is { Success: true } t ? t.Groups[1].Value : "").ToLowerInvariant();
        double score = 5;
        score -= 2 * ErrorWords.Count(w => title.Contains(w));
        score -= ErrorWords.Count(w => lower.Contains(w)) * 0.5;
        score += 1.5 * ProfileWords.Count(w => lower.Contains(w));
        if (OgProfile().IsMatch(body)) score += 6;
        if (JsonLdPerson().IsMatch(body)) score += 5;
        if (title.Contains(user)) score += 5;
        var finalPath = Uri.TryCreate(r.FinalUrl, UriKind.Absolute, out var u) ? (u.Host + u.AbsolutePath).ToLowerInvariant() : "";
        if (!finalPath.Contains(user)) score -= 4; // redirected away from the profile
        if (!lower.Contains(user)) score -= 4;
        return score >= 12 ? CheckStatus.Found : score <= 4 ? CheckStatus.NotFound : CheckStatus.Unknown;
    }

    public static SiteDefinition ToDefinition(string engine, ListSite s) => new()
    {
        Engine = engine,
        Name = s.Name,
        Category = s.Nsfw ? "nsfw" : "misc",
        Nsfw = s.Nsfw,
        ProfileUrl = u => Fill(s.Profile ?? s.Url, u),
        BuildRequest = u => new ProbeRequest(Fill(s.Url, u)) { FollowRedirects = !s.NoRedirects },
        Evaluate = (r, u) => Evaluate(s, r, u),
    };

    /// <summary>Hardcoded lists ported from tools with no data file (see Resources/hardcoded-lists.json).</summary>
    public static IReadOnlyList<ListSite> Embedded(string key)
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Footprint.Core.Resources.hardcoded-lists.json")!;
        using var doc = JsonDocument.Parse(stream);
        var list = new List<ListSite>();
        foreach (var e in doc.RootElement.GetProperty(key).EnumerateArray())
        {
            var rule = e.Str("rule") switch
            {
                "status200" => ListRule.Status200,
                "ok" => ListRule.Ok,
                "not404" => ListRule.Not404,
                "absent" => ListRule.Absent,
                "present" => ListRule.Present,
                _ => ListRule.Status200,
            };
            var markers = e.StrList("markers");
            if (e.Str("marker") is { } m) markers.Add(m);
            var name = e.Str("name") ?? "";
            list.Add(new ListSite(name, e.Str("url")!, rule)
            {
                Markers = markers,
                Profile = e.Str("profile"),
                NoRedirects = e.Bool("noRedirects"),
                MissingOn404 = e.Bool("missingOn404"),
                Nsfw = name.Contains("porn", StringComparison.OrdinalIgnoreCase) ||
                       name is "RedTube" or "Xvideos" or "Badoo" or "OkCupid" or "Mamba",
            });
        }
        return list;
    }

    [GeneratedRegex(@"""([^""]+)""\s*:\s*""([^""]+)""")]
    public static partial Regex PythonDictEntry();

    [GeneratedRegex(@"^\s+""?([^"":]+?)""?\s*:\s*(https?://\S.*)$")]
    public static partial Regex YamlUrlEntry();
}

/// <summary>An engine for a tool whose sites are hardcoded in its source (ported into Footprint).</summary>
public sealed class HardcodedListEngine(EngineInfo info, string key) : ISiteEngine
{
    private IReadOnlyList<SiteDefinition>? _sites;

    public EngineInfo Info { get; } = info;

    public Task<IReadOnlyList<SiteDefinition>> LoadAsync(DataStore store, CancellationToken ct = default) =>
        Task.FromResult(_sites ??= UrlLists.Embedded(key).Select(s => UrlLists.ToDefinition(Info.Id, s)).ToList());
}

/// <summary>An engine for a tool that publishes a plain list of URLs, parsed from its repository at runtime.</summary>
public sealed class DownloadedListEngine(EngineInfo info, DataSource source, Func<string, IEnumerable<ListSite>> parse) : DatasetEngine
{
    public override EngineInfo Info { get; } = info;
    public override DataSource Source { get; } = source;

    public override IReadOnlyList<SiteDefinition> Parse(string text) =>
        parse(text).Select(s => UrlLists.ToDefinition(Info.Id, s)).ToList();

    private static string Url(string template) => template.Trim().Replace("{}", "{u}").Replace("{{ username }}", "{u}");

    private static readonly HashSet<string> AliensEyeNsfw =
    [
        "xvideos", "chaturbate", "royalcams", "redtube", "youporn", "onlyfans", "bongacams", "xhamster", "pornhub", "myfreecams",
        "camsoda", "pornmd", "hentaifoundry", "literotica", "empornium", "pornbox", "porn.com", "cam4", "vporn", "gotporn",
    ];

    public static DownloadedListEngine Sagemode() => new(
        new EngineInfo
        {
            Id = "sagemode", Title = "sagemode", ProjectUrl = "https://github.com/senran101604/sagemode", License = "MIT",
            Description = "~130 sites; found when the page mentions the username and shows no soft-404 phrase.", DefaultEnabled = false,
        },
        new DataSource("sagemode", "https://raw.githubusercontent.com/senran101604/sagemode/HEAD/sites.py", "sagemode-sites.py"),
        text => UrlLists.PythonDictEntry().Matches(text)
            .Where(m => m.Groups[2].Value.Contains("{}"))
            .DistinctBy(m => m.Groups[1].Value)
            .Select(m => new ListSite(m.Groups[1].Value, Url(m.Groups[2].Value), ListRule.Soft404)));

    public static DownloadedListEngine Thorndyke() => new(
        new EngineInfo
        {
            Id = "thorndyke", Title = "thorndyke", ProjectUrl = "https://github.com/rly0nheart/thorndyke", License = "MIT",
            Description = "~230 sites (archived project); found on HTTP 200 without redirects.", DefaultEnabled = false,
        },
        new DataSource("thorndyke", "https://raw.githubusercontent.com/rly0nheart/thorndyke/HEAD/.lib/sites.py", "thorndyke-sites.py"),
        text => UrlLists.PythonDictEntry().Matches(text)
            .Where(m => m.Groups[2].Value.Contains("{}"))
            .DistinctBy(m => m.Groups[1].Value)
            .Select(m => new ListSite(m.Groups[1].Value, Url(m.Groups[2].Value), ListRule.Status200) { NoRedirects = true }));

    public static DownloadedListEngine Search4() => new(
        new EngineInfo
        {
            Id = "search4", Title = "Search4", ProjectUrl = "https://github.com/0xknown/Search4", License = "MIT",
            Description = "35 popular sites; found on HTTP 200.", DefaultEnabled = false,
        },
        new DataSource("search4", "https://raw.githubusercontent.com/0xknown/Search4/HEAD/search4/search4.yml", "search4.yml"),
        text => text.Split('\n')
            .Select(l => UrlLists.YamlUrlEntry().Match(l.TrimEnd('\r')))
            .Where(m => m.Success && m.Groups[2].Value.Contains("{{ username }}"))
            .Select(m => new ListSite(m.Groups[1].Value.Trim(), Url(m.Groups[2].Value), ListRule.Status200)));

    public static DownloadedListEngine AliensEye() => new(
        new EngineInfo
        {
            Id = "aliens-eye", Title = "Aliens Eye", ProjectUrl = "https://github.com/arxhr007/Aliens_eye", License = "MIT",
            Description = "~840 sites scored by a profile-page heuristic adapted from Aliens Eye (without its ML model).", DefaultEnabled = false,
        },
        new DataSource("aliens-eye", "https://raw.githubusercontent.com/arxhr007/Aliens_eye/HEAD/src/aliens_eye/data/sites.json", "aliens-eye-sites.json"),
        text =>
        {
            using var doc = JsonDocument.Parse(text);
            return doc.RootElement.EnumerateObject()
                .Where(p => p.Value.ValueKind == JsonValueKind.String && p.Value.GetString()!.Contains("{}"))
                .Select(p => new ListSite(p.Name, Url(p.Value.GetString()!), ListRule.Heuristic) { Nsfw = AliensEyeNsfw.Contains(p.Name.ToLowerInvariant()) })
                .ToList();
        });
}
