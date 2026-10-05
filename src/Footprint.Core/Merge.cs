namespace Footprint.Core;

/// <summary>All engines' results for one site, merged.</summary>
public sealed class MergedSite
{
    public required string Key { get; init; }
    public required string Site { get; set; }
    public required string Url { get; set; }
    public string Category { get; set; } = "";
    public Dictionary<string, SiteResult> ByEngine { get; } = new();
    public Dictionary<string, string> Profile { get; } = new();

    /// <summary>The most positive status any engine reported (invalid counts as not found).</summary>
    public CheckStatus Status =>
        ByEngine.Values.Select(r => r.Status == CheckStatus.Invalid ? CheckStatus.NotFound : r.Status)
            .DefaultIfEmpty(CheckStatus.Error).Min(); // enum order: Found < Unknown < NotFound < Error

    /// <summary>0-100: how much the "found" verdict can be trusted.</summary>
    public int Confidence
    {
        get
        {
            if (Status != CheckStatus.Found) return 0;
            // Engines are grouped by engine (a site may appear twice in one engine's database).
            var verdicts = ByEngine.Values.GroupBy(r => r.Engine)
                .Select(g => g.Any(r => r.Status == CheckStatus.Found) ? 1 : g.Any(r => r.Status == CheckStatus.NotFound) ? -1 : 0)
                .ToList();
            var found = verdicts.Count(v => v > 0);
            var denied = verdicts.Count(v => v < 0);
            var agreement = (double)found / (found + denied);
            var score = agreement * (50 + 15 * Math.Min(found, 4));
            if (Profile.Count > 0) score += 10;
            if (ByEngine.Values.Any(r => r.Protection.Count > 0)) score -= 5;
            return (int)Math.Clamp(Math.Round(score), 5, 99);
        }
    }

    public void Add(SiteResult r)
    {
        // Keep one result per engine; prefer the most positive one if an engine lists the site twice.
        if (!ByEngine.TryGetValue(r.Engine, out var existing) || r.Status < existing.Status) ByEngine[r.Engine] = r;
        if (r.Status == CheckStatus.Found)
        {
            if (!Uri.TryCreate(Url, UriKind.Absolute, out var current) || current.AbsolutePath is "" or "/") Url = r.Url;
            foreach (var (k, v) in r.Profile) Profile.TryAdd(k, v);
        }
        if (IsNicer(r.Site, Site)) Site = r.Site;
        if (string.IsNullOrEmpty(Category) || Category == "misc") Category = r.Category;
    }

    /// <summary>Prefer a proper name ("Codewars") over a bare domain ("codewars.com") for display.</summary>
    private static bool IsNicer(string candidate, string current)
    {
        static int Score(string s) => (s.Contains('.') ? 0 : 2) + (s.Any(char.IsUpper) ? 1 : 0) - (s.Contains('(') ? 1 : 0);
        return Score(candidate) > Score(current);
    }
}

public sealed class ResultSet(string? username = null)
{
    private readonly Dictionary<string, MergedSite> _sites = new();
    public List<SiteResult> Raw { get; } = [];

    public IReadOnlyCollection<MergedSite> Sites => _sites.Values;

    /// <summary>Adds a result and returns the merged site it belongs to.</summary>
    public MergedSite Add(SiteResult r)
    {
        Raw.Add(r);
        var key = SiteKey.For(r, username);
        if (!_sites.TryGetValue(key, out var site))
            _sites[key] = site = new MergedSite { Key = key, Site = r.Site, Url = r.Url, Category = r.Category };
        site.Add(r);
        return site;
    }

    public IEnumerable<MergedSite> Found =>
        _sites.Values.Where(s => s.Status == CheckStatus.Found)
            .OrderByDescending(s => s.Confidence).ThenBy(s => s.Site, StringComparer.OrdinalIgnoreCase);

    public int Count(CheckStatus status) => _sites.Values.Count(s => s.Status == status);
}
