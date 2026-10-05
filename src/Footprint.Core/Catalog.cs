using System.Reflection;
using System.Text.RegularExpressions;

namespace Footprint.Core;

public sealed record CatalogEntry
{
    public required string Name { get; init; }
    public required string Url { get; init; }
    public required string Section { get; init; }
    public string Summary { get; init; } = "";
    public IReadOnlyList<string> Details { get; init; } = [];
    public int? Sites { get; init; }
    public string? Install { get; init; }
    public bool Maintained { get; init; } = true;
    public int Pros { get; init; }
    public int Cons { get; init; }
    /// <summary>How Footprint uses this tool, or null when it does not.</summary>
    public string? Integration { get; set; }

    public bool IsIntegrated => EngineRegistry.IsIntegrated(Integration);
    public bool IsExcluded => Integration is not null && !IsIntegrated;
}

/// <summary>
/// Parses the curated list at https://github.com/soxoj/osint-namecheckers-list (MIT, (c) soxoj).
/// A snapshot of its README is embedded; <see cref="LoadAsync"/> prefers a fresher downloaded copy.
/// </summary>
public static partial class Catalog
{
    public static readonly DataSource Source = new(
        "namecheckers",
        "https://raw.githubusercontent.com/soxoj/osint-namecheckers-list/HEAD/README.md",
        "namecheckers-README.md");

    private static readonly HashSet<string> Sections =
        ["Open source tools", "OSINT online tools", "Branding", "Toolkits", "Useful links"];

    [GeneratedRegex(@"^- \[(?<name>[^\]]+)\]\((?<url>[^)]+)\)\s*(?:[—–-]\s*(?<summary>.*))?$")]
    private static partial Regex Item();

    [GeneratedRegex(@"~?(\d[\d,]*)\+?\s+(?:sites|networks|platforms|social sites)")]
    private static partial Regex SiteCount();

    [GeneratedRegex(@"`((?:pip|pipx|go|cargo|node|npm|docker)\b[^`]*)`")]
    private static partial Regex InstallCmd();

    [GeneratedRegex("no longer maintained|archived|no longer supported", RegexOptions.IgnoreCase)]
    private static partial Regex Unmaintained();

    [GeneratedRegex(@"\[([^\]]+)\]\([^)]+\)")]
    private static partial Regex MdLink();

    [GeneratedRegex(@"^\s+- ")]
    private static partial Regex SubItem();

    private static string StripMarkdown(string s) => MdLink().Replace(s, "$1").Replace("**", "").Trim();

    public static List<CatalogEntry> Parse(string markdown)
    {
        var raw = new List<(string Name, string Url, string Section, string Summary, List<string> Details)>();
        string? section = null;
        foreach (var line0 in markdown.Split('\n'))
        {
            var line = line0.TrimEnd('\r', ' ');
            if (line.StartsWith("## ")) { section = line[3..].Trim(); continue; }
            if (section is null || !Sections.Contains(section)) continue;
            var m = Item().Match(line);
            if (m.Success)
            {
                raw.Add((m.Groups["name"].Value.Trim(), m.Groups["url"].Value.Trim(), section,
                    StripMarkdown(m.Groups["summary"].Value), []));
                continue;
            }
            if (raw.Count > 0 && SubItem().IsMatch(line))
                raw[^1].Details.Add(StripMarkdown(line.Trim()[2..]));
        }

        return raw.Select(e =>
        {
            var text = string.Join(" ", [e.Summary, .. e.Details]);
            var counts = SiteCount().Matches(text).Select(m => int.Parse(m.Groups[1].Value.Replace(",", ""))).ToList();
            var install = InstallCmd().Match(text);
            return new CatalogEntry
            {
                Name = e.Name,
                Url = e.Url,
                Section = e.Section,
                Summary = e.Summary,
                Details = e.Details,
                Sites = counts.Count > 0 ? counts.Max() : null,
                Install = install.Success ? install.Groups[1].Value : null,
                Maintained = !Unmaintained().IsMatch(text),
                Pros = CountOf(text, "👍"),
                Cons = CountOf(text, "🚫"),
            };
        }).ToList();
    }

    private static int CountOf(string text, string token)
    {
        int n = 0, i = 0;
        while ((i = text.IndexOf(token, i, StringComparison.Ordinal)) >= 0) { n++; i += token.Length; }
        return n;
    }

    public static string Embedded()
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Footprint.Core.Resources.namecheckers.md")!;
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd();
    }

    /// <summary>Loads the catalog (refreshing from GitHub when asked) and annotates each tool with its integration.</summary>
    public static async Task<List<CatalogEntry>> LoadAsync(DataStore? store, EngineRegistry registry, bool refresh = false, CancellationToken ct = default)
    {
        string markdown;
        try
        {
            markdown = store is null
                ? Embedded()
                : refresh || File.Exists(store.PathFor(Source))
                    ? await store.GetAsync(Source, refresh, ct).ConfigureAwait(false)
                    : Embedded();
        }
        catch (InvalidOperationException)
        {
            markdown = Embedded();
        }
        var entries = Parse(markdown);
        if (entries.Count == 0) entries = Parse(Embedded());
        foreach (var e in entries)
            e.Integration = e.Section == "Open source tools" ? registry.IntegrationFor(e.Name) : null;
        return entries;
    }
}
